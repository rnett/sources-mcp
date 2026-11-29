# agent-docs stories

## First contact

An agent in a fresh session has the server's four tools listed by its MCP client and no other context. The developer asks how a library parses dates. The agent reads `read_dependency_sources`'s description: it returns a path to search, the path holds links, and it materializes state. It calls the tool, then runs `rg --follow`, not plain `rg`, because the description told it to follow links. Without that, every search would come back empty.

## The developer browses the site

The developer wants to know what `sync_dependencies`'s `redownload` flag does before letting an agent use it. They open the docs site, find the tool's page and read the parameter table, which matches what the server serves because it was generated from it.
