/// <reference types="vite/client" />
import Alpine from "alpinejs"
import htmx from "htmx.org"
import {
    LngLatBounds,
    Map as MapLibreMap,
    NavigationControl,
    addProtocol,
    setWorkerUrl,
    type ExpressionSpecification,
    type GeoJSONSource,
    type IControl,
    type LayerSpecification,
    type StyleSpecification,
} from "maplibre-gl"
import "maplibre-gl/dist/maplibre-gl.css"
import workerUrl from "maplibre-gl/dist/maplibre-gl-worker.mjs?url"
import { Protocol } from "pmtiles"
import { layers, namedFlavor } from "@protomaps/basemaps"

// On our own origin, so MapLibre starts the worker without a blob: URL.
setWorkerUrl(workerUrl)
addProtocol("pmtiles", new Protocol().tile)

type Basemap =
    | { mode: "style-url"; styleUrl: string }
    | { mode: "pmtiles"; url: string; assetsUrl: string; lang: string; attribution: string }
    | {
          mode: "proxy"
          tilesUrl: string
          maxZoom: number
          assetsUrl: string
          lang: string
          attribution: string
      }

type Points = GeoJSON.FeatureCollection<GeoJSON.Point>

export interface MapHandle {
    map: MapLibreMap
    remove(): void
}

const empty: StyleSpecification = { version: 8, sources: {}, layers: [] }

const satellite = {
    tiles: ["https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}"],
    attribution: "Powered by Esri | Esri, Maxar, Earthstar Geographics, and the GIS User Community",
}

async function baseStyle(basemap: Basemap): Promise<StyleSpecification> {
    if (basemap.mode === "style-url") {
        // A provider that is down or hangs leaves the points on a blank background.
        try {
            const response = await fetch(basemap.styleUrl, { signal: AbortSignal.timeout(8000) })
            if (response.ok) return (await response.json()) as StyleSpecification
        } catch {
            // fall through
        }
        return empty
    }
    const source =
        basemap.mode === "pmtiles"
            ? { type: "vector" as const, url: `pmtiles://${basemap.url}`, attribution: basemap.attribution }
            : {
                  type: "vector" as const,
                  tiles: [new URL(basemap.tilesUrl, location.origin).href],
                  maxzoom: basemap.maxZoom,
                  attribution: basemap.attribution,
              }
    return {
        version: 8,
        glyphs: `${basemap.assetsUrl}/fonts/{fontstack}/{range}.pbf`,
        sprite: `${basemap.assetsUrl}/sprites/v4/light`,
        sources: { protomaps: source },
        layers: layers("protomaps", namedFlavor("light"), { lang: basemap.lang }),
    }
}

function token(name: string): string {
    return getComputedStyle(document.documentElement).getPropertyValue(name).trim()
}

function categoryColour(): ExpressionSpecification {
    return [
        "match",
        ["get", "category"],
        "wild",
        token("--color-map-wild"),
        "not-wild",
        token("--color-map-not-wild"),
        token("--color-map-unknown"),
    ]
}

// Pixels for `uncertainty` metres: one pixel at zoom 0 on 512px tiles is
// 78271.517 m at the equator, shrinking with the cosine of the latitude.
const metresPerPixel: ExpressionSpecification = ["*", 78271.517, ["cos", ["*", ["get", "lat"], Math.PI / 180]]]
const uncertaintyRadius: ExpressionSpecification = [
    "interpolate",
    ["exponential", 2],
    ["zoom"],
    0,
    ["/", ["get", "uncertainty"], metresPerPixel],
    24,
    ["/", ["*", ["get", "uncertainty"], 2 ** 24], metresPerPixel],
]

// Lucide's map and globe icons.
const icons = {
    map: [
        '<path d="M14.106 5.553a2 2 0 0 0 1.788 0l3.659-1.83A1 1 0 0 1 21 4.619v12.764a1 1 0 0 1-.553.894l-4.553 2.277a2 2 0 0 1-1.788 0l-4.212-2.106a2 2 0 0 0-1.788 0l-3.659 1.83A1 1 0 0 1 3 19.381V6.618a1 1 0 0 1 .553-.894l4.553-2.277a2 2 0 0 1 1.788 0z"/>',
        '<path d="M15 5.764v15"/>',
        '<path d="M9 3.236v15"/>',
    ],
    satellite: [
        '<circle cx="12" cy="12" r="10"/>',
        '<path d="M12 2a14.5 14.5 0 0 0 0 20 14.5 14.5 0 0 0 0-20"/>',
        '<path d="M2 12h20"/>',
    ],
}

function icon(shapes: string[]): string {
    return `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${shapes.join("")}</svg>`
}

// Map and Satellite, one pressed at a time.
class BasemapControl implements IControl {
    private container = document.createElement("div")
    satellite = false

    constructor(
        private labels: { map: string; satellite: string },
        private onChange: (satellite: boolean) => void,
    ) {}

    onAdd() {
        const buttons = (["map", "satellite"] as const).map((kind) => {
            const button = document.createElement("button")
            button.type = "button"
            button.className = "spl-map-basemap"
            button.title = this.labels[kind]
            button.setAttribute("aria-label", this.labels[kind])
            button.setAttribute("aria-pressed", String(kind === "map"))
            button.innerHTML = icon(icons[kind])
            button.addEventListener("click", () => {
                this.satellite = kind === "satellite"
                buttons.forEach((b, i) => b.setAttribute("aria-pressed", String((i === 1) === this.satellite)))
                this.onChange(this.satellite)
            })
            return button
        })
        this.container.className = "maplibregl-ctrl maplibregl-ctrl-group"
        this.container.append(...buttons)
        return this.container
    }

    onRemove() {
        this.container.remove()
    }
}

// A font the basemap's glyph server has: the first one its own labels name.
function labelFont(layers: LayerSpecification[]): string[] {
    for (const layer of layers) {
        const font = layer.type === "symbol" ? layer.layout?.["text-font"] : undefined
        if (Array.isArray(font) && font.every((f) => typeof f === "string")) return [font[0] as string]
    }
    return ["Noto Sans Regular"]
}

function fit(map: MapLibreMap, points: Points) {
    if (points.features.length === 0) return
    const bounds = new LngLatBounds()
    for (const f of points.features) bounds.extend(f.geometry.coordinates as [number, number])
    map.fitBounds(bounds, { padding: 48, maxZoom: 12, duration: 0 })
}

export async function mount(el: HTMLElement): Promise<MapHandle> {
    // A history restore brings back a copy of the previous map's canvas and controls.
    el.replaceChildren()
    const basemap = JSON.parse(el.dataset.basemap ?? "{}") as Basemap
    const map = new MapLibreMap({
        container: el,
        style: await baseStyle(basemap),
        center: [0, 20],
        zoom: 1,
        attributionControl: { compact: true },
    })
    map.addControl(new NavigationControl({ showCompass: false }))

    // In the hybrid view the imagery replaces the basemap's areas, and its
    // lines and labels stay on top. `covered` holds those areas' own visibility.
    let covered: { id: string; visibility: "visible" | "none" }[] = []
    const showSatellite = (on: boolean) => {
        if (!map.getLayer("satellite")) return
        map.setLayoutProperty("satellite", "visibility", on ? "visible" : "none")
        for (const { id, visibility } of covered) map.setLayoutProperty(id, "visibility", on ? "none" : visibility)
    }
    const basemapControl = new BasemapControl(
        { map: el.dataset.mapLabel ?? "Map", satellite: el.dataset.satelliteLabel ?? "Satellite" },
        showSatellite,
    )
    map.addControl(basemapControl)

    const show = (points: Points) => {
        ;(map.getSource("records") as GeoJSONSource).setData(points)
        fit(map, points)
        el.dataset.featureCount = String(points.features.length)
    }

    let src: string | undefined
    let pending: AbortController | undefined
    const refresh = async () => {
        const next = document.getElementById(el.dataset.srcFrom ?? "")?.dataset.src
        if (!next || next === src || !map.getSource("records")) return
        src = next
        // Only the latest search's points are drawn.
        pending?.abort()
        const request = new AbortController()
        pending = request
        try {
            const response = await fetch(next, { headers: { Accept: "application/json" }, signal: request.signal })
            if (!response.ok) throw new Error(`${response.status} ${response.statusText}`)
            const points = (await response.json()) as Points
            if (request.signal.aborted) return
            for (const f of points.features) {
                f.properties = { ...f.properties, lat: f.geometry.coordinates[1] }
            }
            show(points)
        } catch (error) {
            if (request.signal.aborted) return
            // Clear the last search's points, and let the next settle try this URL again.
            console.warn("Could not load the map's points", error)
            show({ type: "FeatureCollection", features: [] })
            src = undefined
        }
    }

    // style.load, not load: load waits for the basemap's tiles, which may never come.
    map.once("style.load", () => {
        const basemapLayers = map.getStyle().layers
        covered = basemapLayers
            .filter((layer) => layer.type !== "line" && layer.type !== "symbol")
            .map((layer) => ({ id: layer.id, visibility: layer.layout?.visibility === "none" ? "none" : "visible" }))
        map.addSource("satellite", {
            type: "raster",
            tiles: satellite.tiles,
            tileSize: 256,
            maxzoom: 19,
            attribution: satellite.attribution,
        })
        map.addLayer(
            { id: "satellite", type: "raster", source: "satellite", layout: { visibility: "none" } },
            basemapLayers[0]?.id,
        )
        map.addSource("records", { type: "geojson", data: { type: "FeatureCollection", features: [] } })
        const colour = categoryColour()
        map.addLayer({
            id: "uncertainty",
            type: "circle",
            source: "records",
            filter: [">", ["coalesce", ["get", "uncertainty"], 0], 0],
            paint: {
                "circle-radius": uncertaintyRadius,
                "circle-color": colour,
                "circle-opacity": 0.12,
                "circle-stroke-width": 1,
                "circle-stroke-color": colour,
                "circle-stroke-opacity": 0.5,
            },
        })
        map.addLayer({
            id: "points",
            type: "circle",
            source: "records",
            paint: {
                "circle-radius": 5,
                "circle-color": colour,
                "circle-stroke-width": 2,
                "circle-stroke-color": token("--color-surface"),
            },
        })
        // Labels need the basemap's glyphs, so a blank fallback style has none.
        if (map.getStyle().glyphs) {
            map.addLayer({
                id: "labels",
                type: "symbol",
                source: "records",
                layout: {
                    "text-field": ["get", "code"],
                    "text-font": labelFont(basemapLayers),
                    "text-size": 12,
                    "text-variable-anchor": ["left", "right", "top", "bottom"],
                    "text-radial-offset": 0.8,
                },
                paint: {
                    "text-color": token("--color-text"),
                    "text-halo-color": token("--color-surface"),
                    "text-halo-width": 1.5,
                },
            })
        }
        showSatellite(basemapControl.satellite)
        refresh()
    })

    map.on("click", "points", (e) => {
        const properties = e.features?.[0]?.properties as { id: number; "panel-url": string } | undefined
        if (!properties) return
        // The list page's Alpine scope owns the panel; selectedId shows it.
        ;(Alpine.$data(el) as { selectedId: number | null }).selectedId = properties.id
        htmx.ajax("GET", properties["panel-url"], { target: "#preview-panel-content", swap: "innerHTML" })
    })
    map.on("mouseenter", "points", () => (map.getCanvas().style.cursor = "pointer"))
    map.on("mouseleave", "points", () => (map.getCanvas().style.cursor = ""))

    // A search swaps in a new data URL beside the preserved map.
    document.addEventListener("htmx:afterSettle", refresh)

    return {
        map,
        remove() {
            document.removeEventListener("htmx:afterSettle", refresh)
            pending?.abort()
            map.remove()
        },
    }
}
