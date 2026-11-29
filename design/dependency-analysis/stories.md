# dependency-analysis stories

## The plugin's source

The agent is debugging a custom Gradle task that misbehaves inside the Kotlin Gradle plugin. ORT doesn't report the plugin, because it is on the buildscript classpath, not a project configuration. The agent calls `read_dependency_sources` with scopes `["build:gradlePlugins"]`. The server has run `gradle buildEnvironment`, and the view holds the Kotlin Gradle plugin's sources under that scope. The agent greps it for the task's class and reads the implementation.

## A build that won't cooperate

The developer's machine is offline, and `gradle buildEnvironment` times out. The view is built anyway, from ORT's analysis, and `structuredContent` carries a warning that build-tool dependencies couldn't be discovered. The agent mentions the warning only if it needed a plugin's source.

## A polyglot repository

The repository has a Gradle backend, an NPM frontend and a Go tool. One call returns a view with `maven/`, `npm/` and `go/` trees side by side. The agent searches the one it needs.

## The Python project

The agent calls `read_dependency_sources` on a project with only a `setup.py`. The call fails with an error code and a hint: analyzing it would execute project code, and the developer can enable pip's insecure mode in their ORT config if they trust it. The agent relays that to the developer instead of retrying.
