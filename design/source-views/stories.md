# source-views stories

## The mid-task lookup

The agent is fixing a bug in a Gradle project and suspects a Ktor client function retries on timeout. It calls `read_dependency_sources` with the project root. The first call takes a while: ORT analyzes the build, a few hundred dependencies download and normalize, and the call returns a `sourcesRoot`, the dependency count and the first 200 coordinates. The agent runs `rg --follow "retryOnTimeout" <sourcesRoot>/maven/io.ktor` and reads the two files that match. It gets the answer from the real source and carries on with the fix. Later in the sitting it needs a Jackson detail and calls the tool again. The view is current, so it comes back at once with the same `sourcesRoot`.

## The build changed

Halfway through the sitting the agent bumps a dependency version in `build.gradle.kts`. Before reading that library's source it calls `check_dependencies`, which says the view is stale because the build files' hash changed. It calls `sync_dependencies` with `fresh`. Analysis re-runs, only the new version is downloaded, and the new view's `sourcesRoot` holds the bumped library. The agent reads it there.

## Only what ships

The agent only cares about runtime behaviour. It calls `read_dependency_sources` with scopes `["runtimeClasspath"]`. That matches `runtimeClasspath` in every module (`:app:runtimeClasspath`, `:lib:runtimeClasspath`), so test-only libraries stay out of the tree and its searches return fewer false hits.

## Some sources are missing

One dependency is published without a sources artifact, and its VCS URL is dead. The view comes back anyway. That dependency is listed under `failedDependencies` with the reason, and everything else is searchable. The agent tells the developer that the one library's source wasn't available and works from its API docs instead.

## Next morning

The developer resumes the next day. The old view has aged out and been deleted. The agent calls `read_dependency_sources` again. Analysis runs, but every dependency is already in the CAS, so the new view is built from links and returns quickly.
