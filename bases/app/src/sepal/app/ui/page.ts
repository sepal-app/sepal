import Alpine, { type DirectiveCallback } from "alpinejs"
import collapse from "@alpinejs/collapse"
import focus from "@alpinejs/focus"
import ui from "@alpinejs/ui"
import morph from "@alpinejs/morph"
import htmx from "htmx.org"

window.htmx = htmx

import FormState from "~/js/form-state"
import { queryBuilder, accessionsOnlyFilter, termFilter } from "~/js/query-builder"
import { columnPicker } from "~/js/column-picker"
import { quantityStatus } from "~/js/quantity-status"
import { listSelection } from "~/js/list-selection"
import { defineCombobox } from "~/js/record-combobox-element"
import { defineMapElement } from "~/js/map-element"

window.Alpine = Alpine

Alpine.plugin(collapse)
Alpine.plugin(focus)
Alpine.plugin(morph)
Alpine.plugin(ui)

// Custom elements register themselves; htmx swaps re-run connectedCallback,
// which is the seam a picker has to survive.
defineCombobox()
defineMapElement()

document.addEventListener("alpine:init", () => {
    // setup global directives
    Alpine.directive("form-state", FormState)

    // setup global data components
    Alpine.data("queryBuilder", queryBuilder)
    Alpine.data("columnPicker", columnPicker)
    Alpine.data("quantityStatus", quantityStatus)
    Alpine.data("listSelection", listSelection)
    Alpine.data("accessionsOnlyFilter", accessionsOnlyFilter)
    Alpine.data("termFilter", termFilter)

    // Page-specific directives, registered here because a page reached by an
    // hx-boost swap arrives after alpine:init has fired. Each loads its code
    // the first time an element uses it.
    lazyDirective("media-uploader", () =>
        import("~/routes/media/uploader").then((m) => m.default),
    )
    lazyDirective("rank-field", () =>
        import("~/routes/taxon/form").then((m) => m.rankField),
    )
    lazyDirective("suggestable", () =>
        import("~/routes/taxon/form").then((m) => m.suggestable),
    )
})

function lazyDirective(name: string, load: () => Promise<DirectiveCallback>) {
    Alpine.directive(name, (el, directive, utilities) => {
        load().then((callback) => callback(el, directive, utilities))
    })
}

declare global {
    interface Window {
        applyProvenanceSuggestion: (provenance: string) => void
        applyRankGuess: (rank: string) => void
        applyParentSuggestion: (json: string) => void
    }
}

// Called by the server's suggestion responses on the accession and taxon
// forms. The form code loads on the first call.
window.applyProvenanceSuggestion = (provenance) =>
    import("~/routes/accession/form").then((m) => m.applyProvenanceSuggestion(provenance))
window.applyRankGuess = (rank) =>
    import("~/routes/taxon/form").then((m) => m.applyRankGuess(rank))
window.applyParentSuggestion = (json) =>
    import("~/routes/taxon/form").then((m) => m.applyParentSuggestion(json))

// A rejected save swaps each field's error list in, but not the control — it
// holds what you typed. So the control never learned it was invalid, and the
// styling for that only ever showed on a full page render. The list's id is
// `<field>-errors` and the control's is `<field>`.
function markFieldFromErrors(swapped: Element | null | undefined) {
    if (!(swapped instanceof HTMLElement)) return
    const id = swapped.id
    if (!id.endsWith("-errors")) return
    // Read the list that is now in the document, not the node the event
    // carries: that one has already been replaced, so its content is the
    // empty list from before the swap.
    const list = document.getElementById(id)
    const field = document.getElementById(id.slice(0, -"-errors".length))
    if (!list || !field) return
    if (list.textContent && list.textContent.trim()) {
        field.setAttribute("aria-invalid", "true")
    } else {
        field.removeAttribute("aria-invalid")
    }
}

document.addEventListener("htmx:oobAfterSwap", (evt: Event) => {
    markFieldFromErrors((evt as CustomEvent).detail?.target)
})

// Allow 422 responses to be processed by HTMX for OOB error swaps
document.addEventListener("htmx:beforeSwap", (evt: Event) => {
    const event = evt as CustomEvent
    if (event.detail.xhr.status === 422) {
        event.detail.shouldSwap = true
        event.detail.isError = false
    }
})

// A server error answers an htmx request with an error banner and nothing
// else. HTMX swaps nothing for a 5xx, so apply the banner out of band and
// leave the page alone. It stays an error, so a form doesn't reset.
document.addEventListener("htmx:beforeSwap", (evt: Event) => {
    const detail = (evt as CustomEvent).detail
    if (detail.xhr.status >= 500) {
        detail.shouldSwap = true
        detail.swapOverride = "none"
    }
})

// A write on a record page selects #page-region from its response. A
// response without one -- field errors, a confirmation, a failed save -- is
// out-of-band content only, and swapping it would select nothing and empty
// the page. "none" still applies the out-of-band parts.
document.addEventListener("htmx:beforeSwap", (evt: Event) => {
    const detail = (evt as CustomEvent).detail
    if (detail.target?.id === "page-region"
        && !String(detail.serverResponse).includes('id="page-region"')) {
        detail.swapOverride = "none"
    }
})

// The page's morph swap. It morphs the target into the response's first
// element with Alpine morph, which patches the DOM in place, so whatever
// matches keeps its state and focus. One element is replaced rather than
// patched: one whose x-data changed. Alpine morph would keep it and evaluate
// the new x-data on it, but the bindings already inside it go on reading the
// old data while anything the morph adds reads the new, so the component
// stops reacting. Replaced with the server's markup, it starts as a new
// component.
type MorphHook = (el: Node, toEl: Node, childrenOnly: () => void, skip: () => void) => void
const alpineMorph = (Alpine as unknown as {
    morph: (from: Node, to: Node, options: { updating: MorphHook }) => void
}).morph

htmx.defineExtension("morph", {
    isInlineSwap: (swapStyle) => swapStyle === "morph",
    handleSwap: (swapStyle, target, fragment) => {
        if (swapStyle !== "morph") return false
        const to = fragment instanceof DocumentFragment
            ? fragment.firstElementChild
            : fragment
        // An hx-select that matched nothing leaves nothing to morph to.
        if (!to) return [target]
        alpineMorph(target, to, {
            updating(el, toEl, _childrenOnly, skip) {
                if (el instanceof Element && toEl instanceof Element
                    && toEl.hasAttribute("x-data")
                    && el.getAttribute("x-data") !== toEl.getAttribute("x-data")) {
                    el.replaceWith(toEl.cloneNode(true))
                    skip()
                }
            },
        })
        return [target]
    },
})

Alpine.start()
