# Connect an MCP client

The built-in server lets a Model Context Protocol client inspect and edit the Assembly Workbench. Load a world and open Window → Assembly workbench to watch changes. The default local endpoint is `http://127.0.0.1:25595/mcp`.

## Connect

For Claude Code, run

```bash
claude mcp add --transport http vitruvius http://127.0.0.1:25595/mcp
```

For Claude Desktop, the repository guide uses Node.js and the following entry in `claude_desktop_config.json`.

```json
{
  "mcpServers": {
    "vitruvius": {
      "command": "npx",
      "args": ["-y", "mcp-remote", "http://127.0.0.1:25595/mcp"]
    }
  }
}
```

Enable or disable the server under Window → MCP server (AI clients). The tooltip shows its address. If you changed the port, update the client URL too. The config file is `liskov/local/vitruvius/config/mcp.properties` under the game directory.

```properties
enabled=true
port=25595
```

JVM options `-Dvitruvius.mcp=false` and `-Dvitruvius.mcp.port=26000` override file settings. The server listens on the local computer.

## Inspect and edit

| Tool | Use |
|---|---|
| get_graph | Inspect the graph or export a runnable script with format="script" |
| list_node_types | Discover node sockets, defaults and parameters |
| run_script | Apply graph changes as one undo step |
| preview | Inspect bounds, block counts and errors; request views when needed |
| inspect_blocks | Inspect exact blocks in a layer or box |
| level | Enter a group or go up |
| history | Undo or redo |
| document | Show, list, create, open, save, get or set documents |

Ask the client to inspect the graph, build a small example and report its preview. Changes remain in the open document until saved. Ctrl + Z reverses an edit.

## Graph script example

```text
tower = shape shape=cylinder size=[7,12,7] block=minecraft:stone_bricks
hollow = shell geometry=tower thickness=1
row = array geometry=hollow step=[10,0,0] count=4
output row
display row
```

Use `list_node_types` to check available parameters. Statements can create, set, connect, disconnect or delete nodes. The script runs as one step and reports the failing line if it cannot apply. Request an image when visual inspection helps.

## Offline use

The repository also documents the Gradle CLI for working with scripts and assembly files.

```bash
./gradlew workbenchCli --args="run my_build.vgs --out build.lasm --eval --slice 0"
./gradlew workbenchCli --args="validate build.lasm"
./gradlew workbenchCli --args="eval build.lasm --stats"
```

[Source MCP guide](https://github.com/GermanCGArtist/Vitruvius/blob/docs/handbook-masterplan/docs/user-guide/mcp-server.md) · [Python nodes](python.md)
