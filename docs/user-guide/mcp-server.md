# MCP server: let an AI build node setups

Vitruvius has a built-in [Model Context Protocol](https://modelcontextprotocol.io) server. An AI client such as
Claude Code or Claude Desktop connects to it and edits the **Assembly Workbench** while you watch: it reads the graph,
adds and wires nodes, runs graph scripts, and looks at what it built through rendered preview images.

Every change is one undo step in the open document, so **Ctrl Z** takes back anything you do not like. Nothing is
saved to disk until you (or the AI, with the `save` tool) save.

## Turning it on

The server starts with the game and listens on `http://127.0.0.1:25595/mcp`, on your own computer only: other
computers cannot reach it, and web pages cannot use it. Turn it off or on in the editor (**F6**) under
**Window > MCP server (AI clients)**; the tooltip shows its state and address.

Settings are in `<game>/liskov/local/vitruvius/config/mcp.properties`:

```properties
enabled=true
port=25595
```

The JVM options `-Dvitruvius.mcp=false` and `-Dvitruvius.mcp.port=26000` override the file.

## Connecting a client

A world must be loaded; open the workbench (Window > Assembly workbench) to watch the changes live.

**Claude Code**

```
claude mcp add --transport http vitruvius http://127.0.0.1:25595/mcp
```

**Claude Desktop** and other clients that start their servers as commands go through `mcp-remote` (needs Node.js).
In `claude_desktop_config.json`:

```json
{
  "mcpServers": {
    "vitruvius": { "command": "npx", "args": ["-y", "mcp-remote", "http://127.0.0.1:25595/mcp"] }
  }
}
```

Then ask, for example: *"In the Vitruvius workbench, build a row of five hollow stone-brick towers with oak roofs and
show me a preview."*

## Tools

| Tool | What it does |
|---|---|
| `workbench_status` | Document, file, open graph level, displayed node, live preview state |
| `open_workbench` | Shows the workbench in the game (enters the editor if needed) |
| `list_node_types` | Every node type with its sockets; with `type`, its parameters, defaults and allowed values |
| `get_graph` | Nodes of the open level: wires, socket values, references, changed parameters |
| `add_node`, `set_node`, `connect`, `disconnect`, `delete_nodes` | Single edits |
| `run_script` | A graph script (below): many nodes at once, one undo step, with a preview image of the result |
| `preview` | Evaluates a node and returns images (isometric from any corner, top, front, side) and a summary: blocks, bounds, most used blocks, errors pinned to the failing node, time per node |
| `inspect_blocks` | Exact blocks: a text map of one layer with a legend, or the blocks in a box |
| `display_node`, `arrange`, `enter_group`, `leave_group`, `undo`, `redo` | Same as in the node editor |
| `get_document`, `set_document` | The whole graph as `.lasm` JSON |
| `new_assembly`, `list_assemblies`, `open_assembly`, `save` | Documents (unsaved changes are kept unless the AI passes `discard`) |

## Graph scripts

Graph scripts are a short text form of a node setup. The AI uses them through `run_script`; they are also handy to
paste. One statement per line (or separated by `;`), `#` starts a comment:

```
# a row of four hollow towers
tower = shape shape=cylinder size=[7,12,7] block=minecraft:stone_bricks
hollow = shell geometry=tower thickness=1
row = array geometry=hollow step=[10,0,0] count=4
output row
display row
```

| Statement | Meaning |
|---|---|
| `name = type key=value ...` | Make a node; `name` is the variable (the node is named after it, or `name="..."`) |
| `type key=value ...` | Make a node without a variable |
| `set <node> key=value ...` | Change a node |
| `connect <from>[#output] -> <to>[.socket]` | Wire (the first fitting socket when none is named) |
| `disconnect <node>.<socket>` | Remove a wire |
| `delete <node> ...` | Delete nodes |
| `output <node>` | Wire into the level's Assembly Output |
| `display <node>` | Show the node in the viewport |
| `arrange` | Lay the level out |

- Types are the node type names (`shape`, `array`, `transform`, `repeat`, `noise`...) or menu labels (`"shape generator"`).
- Keys are socket names or labels (setting the socket's own value while nothing is wired into it, like Array's
  `step`) or parameter names (`shape`, `noise`, `keep`...). `list_node_types` lists them.
- Values: numbers, `true`/`false`, vectors `[x,y,z]`, quoted text, block IDs (`minecraft:oak_stairs[facing=east]`),
  enum names in any case (`dome`, `perlin`), or JSON.
- A value that names a script variable wires it: `geometry=tower`. Nodes already in the graph are `@Name`,
  `@"Name with spaces"` or `@<id>`; a second output is `#1` (`parts#1` of a Separate XYZ).
- `ref.count="../Rows/count"` sets a relative reference, `ref.count="=ch(\"../Rows/count\")*2"` an expression.

A script runs as one step: if any line fails, nothing changes and the error names the line.

## Python nodes

For logic that nodes make awkward, the AI can add a **Python** node and write its script with
`set_node {"node": "Python", "params": {"code": "..."}}`. `list_node_types` with `type: python` gives the script API;
`preview` returns what the script printed under `python_output`. See the
[Assembly Workbench guide](assembly-workbench.md#python-node).
