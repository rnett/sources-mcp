# normalization stories

## A grep that hits only source

The agent searches the view for a function name in an npm library that ships TypeScript source, compiled `dist/` output, a minified bundle and sourcemaps. It gets one hit, in the `.ts` file where the function is written, instead of four copies across `dist/`, the bundle and the map.

## A library from git

A JVM library has no sources jar, so ORT checks out its git repository at the tagged version. The view entry contains `com/acme/...` source files at its root, as a sources jar would. It has none of the repository's `docs/`, `examples/`, Gradle wrapper, CI config or lockfiles. When the library is one module of a monorepo, only that module is there.
