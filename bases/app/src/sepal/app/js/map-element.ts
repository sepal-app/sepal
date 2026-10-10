import type { MapHandle } from "~/js/map"

/**
 * <sepal-map> loads MapLibre the first time one is on a page, so no other page
 * downloads it. hx-preserve moves the element across list swaps; a move
 * reconnects it in the same task, so only a real removal tears the map down.
 */
class SepalMap extends HTMLElement {
    handle?: Promise<MapHandle | undefined>

    connectedCallback() {
        if (this.handle) {
            this.handle.then((h) => h?.map.resize())
            return
        }
        // No WebGL or a failed chunk load: warn, and let a later connect try again.
        const handle: Promise<MapHandle | undefined> = import("~/js/map")
            .then((m) => m.mount(this))
            .catch((error) => {
                console.warn("Could not show the map", error)
                if (this.handle === handle) this.handle = undefined
                return undefined
            })
        this.handle = handle
    }

    disconnectedCallback() {
        queueMicrotask(() => {
            if (this.isConnected || !this.handle) return
            this.handle.then((h) => h?.remove())
            this.handle = undefined
        })
    }
}

export function defineMapElement() {
    if (!customElements.get("sepal-map")) {
        customElements.define("sepal-map", SepalMap)
    }
}
