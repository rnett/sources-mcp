# Design: Tool Documentation Auto-Generation

## Architecture
The generator reads `ToolRegistry.metadata` (static entries) and renders markdown pages. The `UpdateTools` service handles the rendering logic, ensuring deterministic output.

## Tool Metadata Model
Tool metadata is defined in `ToolRegistry` using a `ToolMetadata` data class.

### Input Schema Conversion
The `toSdkSchema(meta.inputSchema)` conversion is total, recursive, and field-preserving.
- Properties keys are preserved.
- Required order is preserved (registry order, required-first).
- Per-property type, description, and enumValues are verbatim.
- Defaults are converted as `JsonElement` to native JSON values.
- `minLength` and `maxLength` are converted as ints if non-null.
- `items` are recursively converted if type is "array".
- No field may be dropped.
- Additive SDK defaults (e.g., `additionalProperties`) are excluded from parity.

### JsonElement Default Equivalence
Structural JSON equality is used via `JsonElement` equality after parsing.
- Null vs absent is considered equal.
- Null vs present is a mismatch.
- `1` vs `1.0` are not equal unless they have the same `JsonElement` form.

## Example Contract
To decouple documentation golden files from platform-specific validation, the system uses a curated minimal example.

### Golden Example
The `ToolMetadata.example` field contains a curated minimal valid JSON-schema example (required fields only, satisfies string type + minLength). This is illustrative, deterministic, and platform-independent.
Golden bytes:
```json
{
  "projectRoot": "/tmp/example-project"
}
```
This example must be non-null for all 3 tools at ship.

### Validation Split
- **Docs Golden Equality**: `UpdateToolsRenderTest` asserts that the rendered Example block exactly matches the fixed curated golden bytes.
- **Platform Validation**: `ExampleValidityTest` asserts that (a) the curated example satisfies the JSON schema AND (b) separately, that `ProjectRootValidation` passes for a `platformAbsoluteProjectRoot()` helper (e.g., `Path.of(System.getProperty("java.io.tmpdir")).resolve("sources-mcp-test-<uuid>").toAbsolutePath().normalize().toString()`) and rejects UNC/relative paths.
- **Svc Dispatch**: `ServerToolsMatchRegistryTest` MUST NOT dispatch with the curated example. It constructs `platformAbsoluteProjectRoot()` and proves per-service isolation (svc A handler !== svc B handler; each touches its own service).

**Invariant**: ExampleValidity split invariant: docs golden equality != validator pass. Tests that exercise `ProjectRootValidation` or handler dispatch MUST construct a platform-appropriate absolute path at test runtime via a `platformAbsoluteProjectRoot()` helper.

## Error Table Contract
The authoritative source for Tool Errors is the static `ERROR_HINTS[code]` map in `ToolErrors.kt:38`.

### Reachable Error Codes
Each tool's metadata lists only the error codes reachable by that handler, filtered from the eleven shared codes in `ToolErrors.kt:10`.

### Rendered Hint Text
The `When` cell in the generated markdown is composed as:
`When` cell = `ERROR_HINTS[code]` (`ToolErrors.kt:38`) verbatim, optionally followed by ` — <tool-specific reachability clause>` as defined in that tool's builder.

`ToolError.message` (`ToolErrors.kt:58`) and dynamic text from `toolErrorFor` (`ToolErrors.kt:65`) are NOT part of the static `whenHint`.

## Verification Plan

### Unit Tests
- `ToolRegistryMetadataTest`: Verifies `ToolRegistry` static metadata.
- `ServerToolsMatchRegistryTest`: ensures the server's served tools match the registry.
- `ToolRegistryErrorCodesTest`: verifies the set of reachable error codes for each tool.
- `ExampleValidityTest`: verifies the curated example satisfies the schema and `ProjectRootValidation` (using `platformAbsoluteProjectRoot()`).

### Integration Tests
- `ServedMetadataParityTest`: Instantiates `SourcesMcpServer` with a test environment (per `SourcesMcpServerTest.kt:37`). Connects to the server, captures the listed tools, and for each tool sorted by name, asserts:
    - Served description == metadata description verbatim.
    - Served annotations effective (each hint ?: false) == metadata annotations effective.
    - Served inputSchema required order and set are equal.
    - Properties keys are equal.
    - Per property: type, description, enumValues set, default structural equality, minLength, maxLength, recursive items (null iff null else recursive).
    - Failures print `toolName` + `field path` + `expected` vs `served`.

### Golden-File Tests
- `UpdateToolsRenderTest`: asserts the full-page markdown for each tool is identical to the curated golden files.

## Deployment
- No changes to `SourcesMcpServer.kt` or `UpdateTools.kt` are required for adding new tools.
- The extension invariant: adding a tool requires one `ToolMetadata` entry, one `defsFor` binding line, and one lexical nav line in `mkdocs.yml`.
