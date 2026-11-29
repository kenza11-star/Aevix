# Aevix interchange

## Scene v1

The UTF-8 JSON document has an explicit `schema` of 1 and UUID `id`. Layer UUIDs are stable through edits and export. Scene ordering is bottom to top. Coordinates are in project pixels relative to the canvas center, with positive y down. Local anchor offset, scale, skew, rotation, and translation are followed by recursive parenting. An optional matte uses the referenced layer's rendered alpha. Keys use integer microseconds in project time. The outgoing curve is stored on each key. Color integers are sRGB ARGB, and GPU composition uses premultiplied alpha in sRGB values.

Aevix XML is an XML envelope with the full JSON scene as escaped text. No public mapping to Alight Motion IDs has been established. The importer reports unsupported foreign XML and retains bounded source data in its diagnostic result. Unsupported native XML extensions preserve their exact source in the project. XML is treated as data with document declarations, external entities, network fetches and scripts excluded.

The portable Aevix ZIP holds its versioned manifest, scene JSON, optional original media and font files indexed by SHA-256, and an optional small PNG preview. Package paths and sizes are bounded and entries are checked against recorded digests. Relinking updates the selected layer's source identity only. Out-of-range video is held at the final available frame and mixed audio ends at the source boundary.

## SVG

SVG imports a geometric subset with scene/viewBox placement, inherited solid style, paths and affine transforms. Curves generally become editable nodes and tangents. Complex source paths can retain path data until explicitly sampled. Export writes supported vectors at the selected project time and reports skipped text, media, effects, or unsupported appearances. SVG import never executes active content or fetches external resources.
