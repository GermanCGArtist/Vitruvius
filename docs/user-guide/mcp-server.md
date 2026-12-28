# MCP server: let an AI build node setups

Vitruvius has a built-in [Model Context Protocol](https://modelcontextprotocol.io) server. An AI client such as
Claude Code or Claude Desktop connects to it and edits the **Assembly Workbench** while you watch: it reads the graph,
runs graph scripts, and checks what it built through text summaries or, when needed, rendered preview images.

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

The server keeps its tool list short and its answers compact, because an AI client pays for every tool description and
every answer on each request. The cheapest way to build is one `run_script` call per change.

| Tool | What it does |
|---|---|
| `get_graph` | Header (document, level, displayed node, preview state) and one text line per node, or `format="script"` to dump a runnable GraphScript (including subnets and Python code blocks) |
| `list_node_types` | Every node type with its sockets, one line each; with `type`, its parameters, defaults and allowed values |
| `run_script` | A graph script (below): make, set, wire and delete many nodes at once, one undo step. Answers with a short text summary (blocks, bounds, changes, new issues and errors); `image=true` adds a rendered PNG, `evaluate=false` skips the summary |
| `inspect` | [Spatial inspection](../inspection.md) with checks, saved rules, slices, edit diffs and cropped Minecraft renders |
| `preview` | Text summary of a node: blocks, bounds, most used blocks, errors pinned to the failing node. Pass `views` (isometric from any corner, top, bottom, front, side) to get PNG images, `detail` for time per node |
| `inspect_blocks` | Exact blocks: a text map of one layer with a legend, or the blocks in a box |
| `level` | `enter` a group node to edit its subnet, or `up` to leave |
| `history` | `undo` or `redo` |
| `document` | `show` (open the workbench in the game), `list`, `new`, `open`, `save`, `get` and `set` (the whole graph as `.lasm` JSON). `new` takes `example`: `ice_pipe`, `tower`, `wall`, `tree` or `shelving` |

Images are off by default: a PNG costs far more than the text summary. Ask for one only when the shape itself matters.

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
| `enter <group> [fresh]` / `leave` | Enter a subnet (`assembly` or `repeat`) inline and return to the parent level (`fresh` clears default subnet nodes for clean rebuilds) |
| `code <node> <<<` ... `>>>` | Set a Python node's script from the lines in between |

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
a `code <node> <<<` block in a script. `list_node_types` with `type: python` gives the script API;
`preview` returns what the script printed under `python_output`. See the
[Assembly Workbench guide](assembly-workbench.md#python-node).

## Headless CLI (`WorkbenchCli`)

For zero-MCP offline workflows (for example, an LLM writing scripts to disk or stdin while Minecraft is closed or auto-reloading `.lasm` files), run the pure-Java CLI via Gradle:

```bash
./gradlew workbenchCli --args="run my_build.vgs --out build.lasm --eval --slice 0"
./gradlew workbenchCli --args="dump build.lasm"
./gradlew workbenchCli --args="validate build.lasm"
./gradlew workbenchCli --args="eval build.lasm --stats"
./gradlew workbenchCli --args="types array"
./gradlew workbenchCli --args="example ice_pipe pipe.lasm"
```
