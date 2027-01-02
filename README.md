# Trowel

Trowel is a building toolkit for Paper 26.2: a home-made FastAsyncWorldEdit with the best of
ezEdits, Arceon, goPaint, goBrush and VoxelSniper. Selections, patterns, palettes, masks, noises,
splines, math expressions, sculpting, textures, brushes, a shared schematic library and
quick-action dialogs on the **G** key.

Everything works **by command** (`//set stone`, like WorldEdit) **or by window** (**G** key).
Computing runs off the main thread; only block placement happens on the server thread, spread
over ticks, so the server never freezes.

Other plugins can decide where and by whom Trowel may be used through a small API (see
[For plugin developers](#for-plugin-developers)). Celeste, for instance, restricts it to the
buildable area of a player's own plot.

---

## Installation

- Paper 26.2, Java 25.
- Drop `Trowel-1.0.0.jar` into `plugins/`.
- Nothing else for the Axiom client mod: its server side is built in (see [Axiom](#axiom)).

Build from source:

```bash
./gradlew build                     # build/libs/Trowel-1.0.0.jar
./gradlew publishToMavenLocal       # for plugins that depend on Trowel (Celeste)
```

Trowel compiles against Paper's server internals (for the Axiom port), through paperweight and
a Paper dev bundle. `gradle.properties` points at `26.2.local-SNAPSHOT`, the BlurpWorld fork,
published once with `./gradlew -PpublishDevBundle :paper-server:publishDevBundlePublicationToMavenLocal`
in BlurpWorld. To build against a published Paper instead: `./gradlew build -PpaperVersion=26.2.build.134-stable`.

### Configuration (`plugins/Trowel/config.yml`)

| Key | Default | Meaning |
|-----|---------|---------|
| `limits.max-blocks` | 50000 | Blocks a single operation may change |
| `limits.undo-steps` | 25 | Undoable operations kept in memory per player |
| `limits.disk-undo-steps` | 200 | Older operations kept on disk per player (`history/`), still undoable after a restart, 0: none |
| `limits.session-keep-minutes` | 15 | Minutes a player's history, clipboard and selection are kept after they disconnect, 0: dropped at once |
| `performance.compute-threads` | 0 | Threads computing operations, 0: all cores but two (applied on reload) |
| `performance.blocks-per-tick` | 8192 | Blocks placed per tick (the old `limits.blocks-per-tick` still works) |
| `performance.shared-budget` | true | Operations placing at once share the budget; false: each gets it whole |
| `performance.lag-slowdown.enabled` | true | Fewer blocks per tick while the server is behind |
| `performance.lag-slowdown.start-mspt` | 30 | Tick time (ms) where the slowdown starts |
| `performance.lag-slowdown.full-mspt` | 48 | Tick time (ms) where it reaches `min-percent` |
| `performance.lag-slowdown.min-percent` | 10 | Lowest share of the budget kept under lag |
| `limits.max-chunks` | 1024 | Chunks an operation may read |
| `limits.hard-max-blocks` | 5000000 | Blocks no permission goes past, bypass included |
| `limits.hard-max-chunks` | 16384 | Chunks no permission goes past, bypass included |
| `limits.max-copy-blocks` | 5000000 | Blocks a copy may read (`//copy`, `//schem save`, import), apart from `max-blocks` |
| `limits.hard-max-copy-blocks` | 50000000 | Blocks no permission lets a copy go past, bypass included (~16 bytes each in memory) |
| `tools.reach` | 160 | Reach of the wand and brushes, in blocks |
| `tools.max-brush-size` | 64 | Largest brush radius |
| `tools.stroke-ticks` | 30 | Brush strokes closer than this are undone together |
| `wand.material` | WOODEN_AXE | Item used as the selection wand |
| `axiom.enabled` | true | Axiom support (restart); Axiom's own settings are in `axiom/config.yml` |
| `axiom.permission` | axiom.default | Axiom permission (one node or a list) granted while the player may build |
| `axiom.protocol-version` | 10 | Axiom API version expected from the mod (restart) |
| `axiom.unsupported-version` | warn | Mod on another API version: `kick`, `warn` or `ignore` (restart) |
| `download.port` | 8125 | Port serving `//schem download` and `//schem upload` links, 0: off (open it on your host) |
| `download.url` | (empty) | Public address of that port, e.g. `http://play.example.com:8125`; empty: `server-ip`, or localhost |

### Permissions

| Permission | Default | Meaning |
|------------|---------|---------|
| `trowel.use` | op | Every `//` command, `/trowel`, the wand and brushes |
| `trowel.library.admin` | op | Overwrite or delete anyone's schematics; bring files in: `//schem upload`, `//schem import` and Axiom's import (see [the schematic library](#the-schematic-library)) |
| `trowel.limit.<n>` | - | Blocks an operation may change, e.g. `trowel.limit.200000`, instead of `limits.max-blocks` (highest granted wins, can also lower it) |
| `trowel.limit.chunks.<n>` | - | Chunks an operation may read, instead of `limits.max-chunks` |
| `trowel.limit.copy.<n>` | - | Blocks a copy may read, instead of `limits.max-copy-blocks` |
| `trowel.bypass.limit` | op | All limits at the hard caps |
| `trowel.reload` | op | `/trowel reload` (also from the console), and `/trowel limits <player>` |
| `trowel.axiom` | everyone | Get the Axiom permission (`axiom.permission`) where Trowel lets you build |
| `axiom.*`, `axiomadmin.bypass_region_checks` | | Axiom's own permissions, unchanged from AxiomPaper |

`/trowel limits` shows your effective limits. No permission goes past `limits.hard-max-blocks`,
`limits.hard-max-chunks` and `limits.hard-max-copy-blocks`. `/trowel reload` reads `config.yml` again (limits, tools, wand,
`axiom.permission`, download port and address) without a restart; `axiom.enabled`,
`axiom.protocol-version` and `axiom.unsupported-version` need one, and `axiom/config.yml` is only
read at startup. Reloading restarts the download server, so the links already given stop working.

Where a host plugin governs a world, it decides on top of this permission (see below).

### Data

`plugins/Trowel/` holds `palettes/`, `patterns/`, `masks/`, `formulas/` (one file per player),
`schematics/` (the shared library), `import/` (files for `//schem import`), `history/` (the older
undo history, one folder per player) and `axiom/` (see
[Axiom](#axiom)). When Trowel first starts next to a Celeste install that still
has the old embedded data (`truelle.yml`, `truelle-palettes/`...), it copies it over once.

`audit/` keeps one file a day (`2026-12-13.log`), apart from the server log: every Trowel command
typed, with where the player stood, and every edit, undo and redo with its player, world, box and
block count. Brush strokes name their brush (`tool=brush:<slot>:<type>`). What a window (G key) or
the polygon wand runs is written as the command it stands for (`/trowel poly add 12 64 -3`). Edits
made with the Axiom mod are not in it (Axiom logs them to CoreProtect when it is installed).

---

## Contents

1. [Getting started](#1-getting-started)
2. [The selection](#2-the-selection)
3. [Patterns, palettes and masks](#3-patterns-palettes-and-masks)
4. [Noises](#4-noises)
5. [Fill, shapes, lines](#5-fill-shapes-lines)
6. [Splines](#6-splines)
7. [Expressions](#7-expressions)
8. [Terrain](#8-terrain)
9. [Sculpt and deform](#9-sculpt-and-deform)
10. [Textures](#10-textures)
11. [Decor](#11-decor)
12. [Arceon tools](#12-arceon-tools)
13. [Clipboard and moving](#13-clipboard-and-moving)
14. [Brushes](#14-brushes)
15. [History, progress, limits](#15-history-progress-limits)
16. [Recipes](#16-recipes)
17. [Cheat sheet](#17-cheat-sheet)

---

## 1. Getting started

- **G key** (quick actions) or `//menu`: every operation in windows, by category.
- `//help`: the categories, clickable; `//help <category>` its commands, `//help <command>` its
  usage, `//help patterns|masks|noises` the syntax. A mistyped command or block gets a
  "Did you mean ...?". `/trowel <action>` works too (`/trowel set stone`).
- **Completion** (Tab) suggests everything: blocks and their states, palettes, noises, shapes, flags.

First steps:

```
//wand                      the wand
(left click, right click)   both corners of the selection
//set stone                 fills the selection
//undo                      goes back
```

---

## 2. The selection

**The wand** (`//wand`) works from afar: a click in the air aims at the block you look at.

| Wand gesture | Effect |
|--------------|--------|
| Left click / right click | First / second corner |
| Sneak + right click | Expands the selection to the aimed block |
| Sneak + left click | Adds a spline point |

| Command | Effect |
|---------|--------|
| `//pos1` `//pos2` | Corner at your feet |
| `//hpos1` `//hpos2` | Corner on the aimed block |
| `//sel` `//size` | Clear, size |
| `//expand <n> [direction]`, `//expand vert` | Pushes a face; full height |
| `//contract <n> [direction]`, `//shift <n> [direction]` | Pulls in a face; shifts the selection |
| `//outset <n>`, `//inset <n>` | Grows, shrinks on every face |
| `//next [direction] [gap]` | Shifts the selection by its own size |
| `//selhere [pos1\|pos2\|center]` | Brings the selection to your feet |
| `//enc <mask>` | Shrinks the selection around what the mask selects |
| `//selnear <radius> <mask>` | Selects what the mask selects around you |
| `//count <mask>`, `//distr` | Count, block distribution |
| `//poly`, `//poly add [x y z]`, `//poly undo`, `//poly clear` | Polygon wand; adds a point (your feet), removes the last, clears |
| `//poly shape <points> <radius> <r(a)>` | A polygon around you whose radius follows a formula of the angle `a` (also `t` from 0 to 1 and the point number `i`): `//poly shape 24 12 1+0.3*cos(5*a)`, or a saved formula like `$petals` |
| `//sel cyl [r] [h]`, `//sel sphere [r]` | Cylinder or sphere that fits in the selection, or around your feet with a radius |
| `//sel convex`, `//convex add [x y z]`, `//convex undo`, `//convex clear` | Convex selection with the polygon wand; adds a point, removes the last, clears. Alias `//hull` |
| `//sel cuboid`, `//sel` | Back to a plain box; clears the selection |

**The polygon wand** (`//poly`, a breeze rod) draws a polygon seen from above, up to 100 points:
right click adds the aimed block, left click removes the last point, sneak + left click clears.
It closes by itself. The height goes from the lowest to the highest point: `//expand vert` or
`//expand <n> up` to raise it, the polygon stays. Operations on the selection (`//set`, `//replace`,
`//setbiome`, `//copy`, `//cut`, `//move`, `//stack`, `//count`, sculpting...) only touch its inside.
`//shift` and `//move` carry the polygon along; pushing a side (`//expand <n> east`) or clicking a
corner with the axe makes it a box again. `//poly` after a convex selection switches the wand back
to polygon points.

**Round and convex selections.** `//sel cyl` and `//sel sphere` turn the selection box into the cylinder
or the sphere that fits in it (elliptic when the box is not square); they follow `//expand`, `//shift`
and `//move`. `//sel cyl <r> [h]` and `//sel sphere <r>` make one around your feet instead.
`//sel convex` gives the polygon wand for points anywhere in space: the selection is the hull that wraps
them (up to 100); `//shift` and `//move` carry it, pushing a side makes it a box again. Every operation
that works on the polygon works on them too, and `//sel cuboid` or a corner click goes back to a box.
`//smear` and `//revolve` still copy the whole box.

The **direction** is `me` (where you look, the default), `up`, `down`, `north`, `south`, `east`, `west`,
or a diagonal: `northeast`, `northwest`, `southeast`, `southwest` (`ne`, `nw`, `se`, `sw`), or several joined
by commas, like `north,up` or `ne,down`. `//stack` then offsets each copy by the selection's size on every axis.
`me` snaps to up, down or the nearest side, except with `//move <n> me`, which follows your exact look
(any yaw and pitch); `//move <n>` alone keeps the snapped direction.

---

## 3. Patterns, palettes and masks

### Patterns: what gets placed

| Syntax | Effect |
|--------|--------|
| `stone`, `oak_slab[type=top]` | A block, with its state |
| `60%stone,40%andesite` | A weighted random draw |
| `251:8` | A numeric block id from before 1.13, as in ezEdits (here light gray concrete) |
| `checkpoint` | A host marker by name (when the host plugin provides markers): it becomes a real marker |
| `#hand`, `#hotbar`, `#aim` | The held block, your hotbar (weighted by amounts), the aimed block |
| `##magma` | A ready-made palette, at random |
| `#logs`, `#minecraft:flowers` | A block tag: a random block of it |
| `^oak_stairs`, `^[waterlogged=false]` | Keeps the state of the block in place (facing, half...): only the type or the given properties change |
| `$desert`, `$minecraft:cherry_grove` | Sets the biome (blocks stay); `60%$plains,40%$forest` mixes |

### Palettes: blocks in an order

A palette is an **ordered** list. A noise, a gradient or an expression picks a block by its
place: the start for 0, the end for 1.

| Syntax | Effect |
|--------|--------|
| `stone,andesite,##grayscale` | One after the other |
| `-##magma` | Reversed |
| `##grayscale(3:8)` | From the 3rd to the 8th block |
| `gold_block*10` | Repeated |
| `-[##magma,gold_block]` | A group treated as one piece |

Ready-made palettes: `//palette list` (or `//palettes`). Among them: grayscale, graywarm, graycold, stone,
deepslate, magma, lava, fire, glowblue, glowpurple, gloworange, glowgreen, ice, ocean, blue, red,
green, moss, grass, dirt, sand, redsand, badlands, brown, bark, wood, cherry, nether, warped, end,
copper, gold, sunset, rainbow, snow, crystal, glass, bluestained, mud, basalt, marble.

| Command | Effect |
|---------|--------|
| `//palette show <palette>` | Lists its blocks |
| `//palette edit [name]` | Mouse editor: click blocks in your inventory, move slots to reorder, a stack's amount = its repetitions, Shift + click removes, then Save |
| `//palette sort <palette>` | Sorts it from darkest to lightest |
| `//palette place <palette> [direction]` | Places it in a row on the aimed block |
| `//palette swap <from> <to>` | In the selection, each block becomes the one of the same rank in the other |
| `//palette save <name> <palette>` | Saves it for you: then `##name` |
| `//palette delete <name>` | Deletes it |

### Palette patterns

| Pattern | Effect |
|---------|--------|
| `#noise[palette][noise][scale][seed]` | A noise walks the palette |
| `#cracks[palette][scale]` (and every other noise) | Shortcut: `#marble[##marble][12]` |
| `#local[palette][noise]` | The noise follows the shape (spline) instead of the world |
| `#expr[palette][expression]` | The expression (0 to 1) picks the block; negative, nothing is placed |
| `#expri[palette][expression]` | Same, but the value is the block number |
| `#gradient[palette][axis][noise][blend]` | Gradient: `y`, `x`, `z`, `-y`, `radial`, `sphere`, a vector `1,1,0`, or in a spline `t`, `u`, `v`, `r`, `a` |
| `#vgradient[palette][x,y,z][distance]` | Gradient from you, along a vector |
| `#rgradient[palette][distance]` | Gradient around you |
| `#random[palette]`, `#stripes[palette][axis][width]` | Random; in stripes |
| `#clipboard[dx,dy,dz]` | The clipboard repeated as tiling |
| `#color[#ff8800][n]` | The block closest to a color (`red`, `255,136,0`...) |

The older forms still work: `#noise:ridged:8:a,b`, `#voronoi:6:a,b`, `#gradient:a,b`,
`#palette:stone`.

### Named patterns and masks

| Command | Effect |
|---------|--------|
| `//pattern save <name> <pattern>` | Saves a pattern: then `@name` wherever a pattern is asked |
| `//mask save <name> <mask>` | Saves a mask: then `@name` wherever a mask is asked |
| `//pattern list`, `//mask list`, `show <name>`, `delete <name>` | View, type, delete them |

```
//pattern save walls 50%stone_bricks,30%cracked_stone_bricks,20%mossy_stone_bricks
//mask save ground #surface&!water
//set @walls            //brush size 4 then pattern @walls, mask @ground
```

### Formulas

A formula is text saved under a name; `$name` anywhere in a command is replaced by it before the
command runs, so it can hold several arguments at once.

| Command | Effect |
|---------|--------|
| `//formula save <name> <text>` | Saves it for you: `//formula save hills perlin(fo:5) 48 80`, then `//terrain $hills` |
| `//formula list`, `//formula show <name>`, `//formula delete <name>` | View (click to type it), show, delete. Aliases `//formulas`, `//fx` |

Ready-made: `$alps`, `$rolling`, `$terraces`, `$crackle` (for `//terrain`), `$petals`, `$blob`, `$egg`
(for `//poly shape 24 12 ...`), `$ribbed`, `$twisted` (for `//spline expr <pattern> 4 ...`). A formula
of yours with the same name wins. A formula cannot use another one.

### Masks: what may be touched

Several terms separated by spaces or `&` must all be true. `!` negates.

| Mask | True for |
|------|----------|
| `stone,dirt`, `!air` | These blocks; everything but air |
| `#existing`, `#air`, `#solid` | Not air; air; solid blocks |
| `#surface`, `#floor`, `#ceiling`, `#wall`, `#exposed` | Top, bottom, sides, open to the air |
| `#fullblock`, `#lightsource`, `#attached` | Full blocks, light sources, attached to something |
| `#marker`, `#marker:checkpoint` | Real host markers (not blocks that merely have their material) |
| `>grass_block`, `<stone` | Placed on; under |
| `~water@2` | Within 2 blocks of water |
| `#near[mask][3]`, `#above[mask][d]`, `#below[mask][d]`, `#prox[mask][d]` | At a distance from another mask |
| `#y:60:80`, `#slope[0][40]` (or `#angle:0:40`) | Height; slope of the relief in degrees |
| `#noise[noise][threshold]`, `#cracks[8][50]` | Where the noise exceeds the threshold (or covers 50%) |
| `#palette[palette]`, `#color[red][30]` | The blocks of a palette; of a color |
| `#ygradient[60][90]`, `#ambient[4]`, `%30`, `#random[30]` | Random height gradient; surrounded by air; random |
| `#logs`, `#tag[leaves]`, `oak_log,#flowers` | A block tag, alone or in a list |
| `$desert`, `#biome[desert]` | Blocks in that biome |
| `=x*x+z*z<100` | An expression (it takes the whole end of the mask) |

`//gmask <mask>` applies a mask to every operation; `//gmask` alone removes it.
`//gsmask <mask>` (source mask) limits what `//copy`, `//cut`, `//move` and `//stack` take;
`//gsmask` alone removes it.

---

## 4. Noises

### Trowel noises

`fractal`, `smooth`, `ridged`, `billow`, `warp` (swirls), `terrace`, `marble`, `strata`, `cells`,
`distance`, `cracks`, `rings`, `waves`, `columns` (basalt), `drips`, `spiral`, `checker`,
`hexagons`, `dither`, `white` (random), `turbulence`, `electric` (lightning).

### Tuned noises

Write `type(setting:value,...)`, as in ezEdits:

```
cellular(f:0.2,cr:edge,cj:0.8)
perlin(f:0.05,ft:ridged,fo:5,wa:12)
gabor(go:45,gf:3)
```

Types: `perlin`, `value`, `valuecubic`, `white`, `cellular`, `gabor`, and each noise above.

| Setting | Meaning |
|---------|---------|
| `f`, `sc`, `s` | Frequency (0.1 = patches of 10 blocks), scale in blocks, seed (-1 = random) |
| `x`, `y`, `z` | Stretch an axis (`y:0.1` lengthens ten times vertically) |
| `ft`, `fo`, `fl`, `fg` | Fractal (none, fbm, ridged, billow, pingpong), octaves, lacunarity, gain |
| `cj`, `cd`, `cr` | Cells: disorder, distance (e, sq, man, cheb, hybrid), return (cell, 1, 2, add, sub, mul, div, edge) |
| `gf`, `gr`, `gn`, `go`, `gj` | Gabor: stripes, size, count, orientation, disorder |
| `wa`, `wf`, `wo` | Noise warp: amplitude in blocks, frequency, octaves |
| `i`, `l`, `u`, `p`, `c`, `st` | Invert, lower and upper bounds, power, contrast, steps |

---

## 5. Fill, shapes, lines

| Command | Effect |
|---------|--------|
| `//set <pattern>` | Fills the selection |
| `//replace [mask] <pattern>` | Replaces what the mask selects |
| `//setbiome <biome>` | Biome of the selection (grass, leaves, water and sky colours), by 4x4x4 cells; undoable |
| `//walls`, `//outline`, `//center <pattern>` | Walls, six faces, center |
| `//overlay <pattern> [thickness]` | Places on top of the relief |
| `//hollow [thickness] [pattern]` | Hollows, keeping a shell |
| `//naturalize`, `//smooth [passes] [mask]` | Grass-dirt-stone; smooths the relief (only what the mask selects) |
| `//typereplace oak spruce` | Changes wood type keeping the shapes |
| `//fixconnect` | Redoes the connections of fences, panes, walls |
| `//sphere`, `//hsphere <pattern> <radius>[,ry,rz]` | Ball at your feet, solid or hollow |
| `//cyl`, `//hcyl <pattern> <radius>[,rz] [height]` | Cylinder |
| `//pyramid`, `//hpyramid <pattern> <size>` | Pyramid |
| `//cone`, `//hcone <pattern> <radius> <height>` | Cone |
| `//line <pattern> [thickness]` | Line from corner 1 to corner 2 |
| `//rope <pattern> [sag] [thickness]` | Hanging rope |
| `//arch <pattern> [height] [width] [thickness]` | Arch bridge |

---

## 6. Splines

The spline is the most powerful tool: a **shape swept along points**.

**1. Place the points**: `//point` on the aimed block (or sneak + left click with the wand).
Without points, the spline follows the polygon selection (`//poly`) as a closed loop, through each point
at its height; with a convex selection (`//sel convex`) it goes through the convex points in the order they
were placed; without any of these, it goes from corner 1 to corner 2.

| Command | Effect |
|---------|--------|
| `//point` / `//point here` | Adds the aimed block / your feet |
| `//point undo`, `//point clear`, `//point list` | Removes the last, clears all, lists |
| `//point move <n>` | Moves the n-th point to the aimed block |
| Wand, sneak + left click | Picks up the nearest spline or loft point, the next sneak + left click puts it down (polygon wand: sneak + right click for polygon and convex points) |
| `//point sel`, `//point reverse`, `//point insert <n>` | Both corners become the points; reverse; insert |
| `//catenary <points> [sag] [up\|down]` | Replaces the points with a catenary (or an arch with `up`) between the first and last point, or both corners |

**2. Place the spline**:

```
//spline [shape] <pattern> [radii] [flags]
```

```
//spline stone 3                      a tube of radius 3
//spline star(S:6,D:0.4) quartz_block 5
//spline chain iron_block 4
//spline helix(B:4) ##glowblue 6 -e round
```

### Radii

| Syntax | Effect |
|--------|--------|
| `5` | 5 everywhere |
| `1,12` | From 1 at the start to 12 at the end |
| `1,12,1` | 12 in the middle |
| `1,0.2:12,1` | 12 reached at 20% of the way |

### Flags

| Flag | Effect |
|------|--------|
| `-t <degrees>` | Twist (degrees per diameter travelled) |
| `-r <a>` or `-r <a,b>` | Fixed roll, or from start to end |
| `-s <n>` | Stretches (above 1) or squashes the shape along the path |
| `-e flat\|soft\|round\|spike\|cube` | The caps |
| `-n consistent\|horizontal\|upright` | Follows the bends, stays flat, stays upright |
| `-q fast\|balanced\|high\|exact` | Quality |
| `-p tension:bias:continuity` | The curve between the points (-1 to 1) |
| `-h`, `-c`, `-m <mask>` | Hollow, closed loop, what it may replace |

A closed loop (`-c`, or the `//poly` polygon) with the default `-p` goes round through its points:
three points give a circle.
| `-w <profile>` | Shaping blocks on the surface, like ezEdits smoothblocks: `Slabs`, `SlabsAndStairs`, `SlabsAndStairs2D`, `Panes`, `Layers`. Options: `Slabs(Slab:acacia,Coverage:0.3)` |

### Shapes

Settings go in parentheses, by letter or by name: `star(S:6,D:0.3)`. `//spline help <shape>`
details them.

**2D sections** (the cut): `circle`, `square`, `diamond`, `rounded(R)`, `supercircle(E)`,
`circles(C,F)` (`rope` = twisted by 90), `strands(C,S)`, `pipe(I)`, `halfpipe(I)`, `polygon(S)`,
`triangle`, `rectangle(X1,Y1,X2,Y2)`, `star(S,D)`, `flower(C,D)`, `cross(W)`, `crescent(O,R)`,
`gear(T,D,I)`, `heart`, `ellipse(X,Y)`, `roof(H,D,N)`, `road(T,N)`.

**3D shapes** (what repeats along the path): `beads`, `cubes`, `braids`, `chain`, `fishnet`,
`honeycomb`, `oscillate` (ribs), `rings`, `scales`, `noodles`, `spring`, `helix` (twisted blades),
`stones` (loose stones), `bumps`, `thorns`, `dna` (double helix), `lattice`, `bamboo`.

**Advanced shapes**:

| Shape | Effect |
|-------|--------|
| `//spline noise <palette> [radii] [noise] [depth] [-i expression]` | A noise eats the tube; the palette goes from the bottom to the surface. Same formula as ezEdits; `-i` replaces it (x, y, z, n, d, r, t, and xx, yy, zz the squares) |
| `//spline expr <palette> [radii] <expression>` | Your own shape: x, y the cut (-1 to 1), z along the path |
| `//spline clipboard [radii] [-z]` | The clipboard repeated along the path (stretched with `-z`) |

### Example: a DNA double helix as an expression

In `//spline expr`, **x and y** are the cut (the radius is 1), **z** moves along the path
(1 = one radius travelled), **r** is the distance to the axis. The returned value picks the block
in the palette: `0.08` the 1st of six, `0.25` the 2nd, `(b+0.5)/6` the (b+1)-th; 0, nothing.

```
//palette save dna light_blue_concrete,white_concrete,red_concrete,yellow_concrete,lime_concrete,blue_concrete
//spline expr ##dna 6 k=z*1.05;c=cos(k);v=sin(k);u=x*c+y*v;n=floor(z/0.6);p=floor(fract(sin(n*78.2)*4e4)*4);b=u>0?p+2:p+2+(p%2?-1:1);r*r+0.5625-1.5*abs(u)<0.06?(u>0?0.08:0.25):(fract(z/0.6)<0.3&&abs(x*v-y*c)<0.15&&abs(u)<0.75?(b+0.5)/6:0)
```

| Piece | Role |
|-------|------|
| `k=z*1.05;c=cos(k);v=sin(k)` | The angle of the strands turns as you go: one turn every 6 radii |
| `u=x*c+y*v` | The position along the axis of both strands (positive: side of the 1st) |
| `r*r+0.5625-1.5*abs(u)<0.06` | Distance to the closest strand, placed at 0.75 from the axis, thickness 0.25 |
| `n=floor(z/0.6)` | The rung number: one every 0.6 radii, ten per turn |
| `p=floor(fract(sin(n*78.2)*4e4)*4)` | A fixed random value per rung: the base pair (A-T, T-A, G-C, C-G) |
| `b=u>0?p+2:p+2+(p%2?-1:1)` | The base of each half of the rung, its complement opposite |
| `fract(z/0.6)<0.3&&abs(x*v-y*c)<0.15` | The rung: a thin slice, in the plane of both strands |

To change it: `1.05` (twist), `0.75` and `0.5625` (= 0.75 squared, strand spacing), `0.06`
(thickness squared), `0.6` (rung spacing). The ready-made shape `//spline dna(K,T,R,P,H) <pattern> 6`
does the same without colors per base.

### Textures that follow the shape

```
//spline circle #local[##bark][perlin(y:0.1,f:0.4)] 6     bark along the trunk
//spline circle #gradient[##magma][t] 4                     gradient from start to end
//spline circle #gradient[##ice][r] 5                       from the core to the skin
```

---

## 7. Expressions

The syntax is WorldEdit's. **True means positive.**

- Operators: `+ - * / % ^`, `== != < <= > >=`, `&& || !`, `? :`, `= += -= *= /=`, `++ --`
- Statements: `a; b`, `if (c) { } else { }`, `while (c) { }`, `for (i = 0, 9) { }`, `break`, `return`
- Functions: `//functions` (sin, sqrt, clamp, lerp, smoothstep, fract, mod, noise, cracks,
  perlin, voronoi, sdsphere, sdtorus, smin, random...). `solid(dx,dy,dz)` and `air(dx,dy,dz)`
  read the world around the block.

| Command | Effect |
|---------|--------|
| `//generate <pattern\|palette> <expression>` | Places where the expression is positive. x, y, z go from -1 to 1 in the selection |
| `//generate -h ...` | Hollow |
| `//generate -c ...`, `-o`, `-r` | x, y, z in blocks from the center, from you, or world coordinates |
| `//deform <expression>` | Changes x, y, z: each block takes the one at the computed place |

With a palette, the value (0 to 1) picks the block:

```
//g stone x*x+y*y+z*z<1                              a ball
//g ##magma (y+1)/2                                  gradient from bottom to top
//g stone sdtorus(x,y,z,0.6,0.25)<0                  a ring
//g stone x*x+y*y+z*z<1-0.3*noise(x*3,y*3,z*3)       a rock
//deform y-=0.2*sin(x*5)                             a wave
```

---

## 8. Terrain

| Command | Effect |
|---------|--------|
| `//terrain <relief\|noise> [scale] [strength %] [layers]` | The selection becomes terrain: hills, mountains, plains, dunes, mesa, islands, craters, canyons, volcanoes, valleys, warped, or any noise used as a heightmap: `simplex`, `manhattan`, `chebyshev`, `euclidean`, `fractal`, `ridged`, `billow`, `cellular(cd:man,cr:edge)`, `simplex(ft:ridged,fo:6,s:42)`... Layers: top, under, deep, for example `grass_block\|dirt\|stone`. Alias: `//terragen` |
| `//heightmap <palette> <noise> [scale] [height %]` | A relief drawn from a noise, painted bottom to top |
| `//noise <pattern\|palette> <noise> <scale> [threshold %] [-k]` | Rocks, islands, clouds where the noise exceeds the threshold; `-k` keeps what is there (fills air only) |
| `//carve <noise> <scale> [threshold %]` | Carves: caves, holes |
| `//roughen <noise> [scale] [amplitude]` | Makes a relief less smooth |
| `//erode [drops per column] [deposit]` | Hydraulic erosion: water drops run down the relief, dig gullies and ravines and leave their sediment at the foot of the slopes (with the `deposit` pattern, like `gravel` or `sand`, or the same terrain). 3 drops per column by default, up to 20; works on the height of each column, so overhangs are not eroded |
| `//erode thermal [passes] [deposit]` | Thermal erosion: slopes steeper than their ground can hold collapse, and the fallen material piles up at their foot as scree (`deposit`: e.g. `gravel`). Loose ground (sand, gravel, dirt, grass, snow...) holds one block of drop per block, anything else two. 30 passes by default |
| `//rivers [min area]` | Where the water goes: hollows of at least 9 columns fill into lakes up to their rim, and a river is dug wherever at least `min area` columns drain (1 block wide, 3 past 4 times that, 5 past 16 times). Default: a fortieth of the selection, at least 20. Alias `//lakes` |
| `//ecoscatter <palette dry to wet> [density %]` | Scatters plants by how wet the ground is: water draining there, water within 3 blocks, slopes facing the sun and summits drier. The palette goes from dry to wet: `//ecoscatter dead_bush,short_grass,fern 30`. Nothing on cliffs. Alias `//eco` |
| `//scatter <pattern> [density %] [mask]` | Scatters grass and flowers |
| `//flowfield <palette> [lines\|%] [iterations] [velocity] [palette scalar] [noise]` | Flow field, like ezEdits: lines start at random on the relief, follow the direction a noise gives and repaint the surface. Where lines cross, the palette goes one block further per pass (the scalar speeds that up). Defaults: `10%` of the columns, 32 steps, velocity 1, scalar 1, `perlin` at scale 50. Also `//flow` |
| `//flowfield ... -i <inertia> -g <x,y,z> -m <mask>` | Inertia (0 to below 1: lines bend less), a pull added at each step, where lines may start |
| `//flowfield ... -c -f -t` | Follows the curl of the noise (swirls), fills the untouched surface with the first block, lines through the volume in 3D |
| `//snow`, `//thaw`, `//green` `[radius]` | Snow, thaw, grass |
| `//snowdrift <wind direction> [strength]` | Snow blown by the wind (towards `east`, `northwest`...): deep drifts behind walls and on the lee side of ridges (up to a snow block and 8 layers), one layer on open ground, bare crests facing the wind. Strength 1 to 4. Alias `//drift` |

---

## 9. Sculpt and deform

| Command | Effect |
|---------|--------|
| `//smooth3d <radius> [passes] [bias]` | Smooths volumes in 3D (positive bias: inflates) |
| `//inflate <radius>`, `//deflate <radius>` | Inflates, thins |
| `//surface rockify <radius> [size]` | The skin becomes rocky |
| `//surface fuzzify\|voronoify\|noisify ...` | Fuzz; facets; your own noise. `-c` digs only, `-e` bulges only |
| `//voronoialize [size] [gap] [seed]` | Splits into Voronoi cells |
| `//hexagonalize [size] [gap] [angle]` | Hexagonal columns (basalt organs) |
| `//voxelize <size> [gap] [disorder]` | Big cubes |
| `//noisedeform <noise> [strength] [-h\|-v]` | Warps with a noise |
| `//twist <degrees> [axis]` | Twist |
| `//rotatesel <degrees> [axis] [-r]` | Rotates by any angle; `-r` raw, without polishing details |
| `//taper <factor> [axis]` | Tapers (below 1) or flares |

The work area (selection plus the radius margin) is limited to 8 million blocks.

---

## 10. Textures

```
//texture <type> <mask> <palette> [setting:value...]
```

Repaints a build already placed. **The start of the palette goes to light and bumps, the end to
hollows and shade**: with `##grayscale` (black to white), write `-##grayscale`.

| Type | Effect |
|------|--------|
| `ambient` | As in ezEdits: the start of the palette goes to hollows and nooks, flat surfaces to the middle, edges and bumps to the end. `##grayscale` darkens the hollows |
| `curvature` | Edges on one side, nooks on the other |
| `sun` | By orientation towards the sun; `shadows:0.5` adds cast shadows |
| `light` | A lamp at your position |
| `axis` | Gradient along an axis (`relative:true`: column by column) |
| `noise`, `cells`, `random` | Noise, cells, random |
| `depth`, `slope` | Distance to air, slope |
| `blend`, `shift` | Soften transitions; shift each block within the palette |

Settings: `radius:3`, `brightness:0.1`, `contrast:0.5`, `dir:0.3,-1,0.2`, `interval:0,180`,
`shadows:0.3`, `axis:y`, `relative:true`, `amount:24`, `noise:perlin(f:0.1)`, `dither:0.6`.

```
//texture ambient #existing ##grayscale radius:3
//texture sun #existing ##sand shadows:0.4
```

---

## 11. Decor

| Command | Effect |
|---------|--------|
| `//vines <mask> <pattern> [%] [min] [max]` | Hanging vines |
| `//moss <pattern> [amount %] [smoothing]` | Moss patches |
| `//fill <pattern> <radius> [depth]` | Fills the hole you stand in |
| `//replacenear <radius> <mask> <pattern>`, `//removenear <mask> [radius]` | Around you, no selection needed |
| `//removeabove [radius] [height]`, `//removebelow [radius] [depth]` | Clears above your head, below your feet |
| `//up <height>` | Goes up that many blocks and stands on a glass block (placed only over air), like WorldEdit |
| `//debugstick` | A debug stick that works without op or creative (see below) |
| `//tree <species> [height] [seed]` | Grows a tree at your feet: oak, birch, spruce, pine, jungle, acacia, dark_oak, cherry, willow, palm, mangrove, dead. Same seed, same tree |
| `//forestgen <species[,species...]\|mix> [density %] [height]` | A forest on the ground of the selection, trees spaced by their size. Alias `//forest` |
| `//drain <radius> [-w]` | Removes water and lava around you; `-w` also dries waterlogged blocks |
| `//fixwater <radius>`, `//fixlava <radius>` | Flowing water (lava) around you becomes still |
| `//remove <kind> <radius>` | Removes entities: `items`, `arrows`, `xp`, `boats`, `minecarts`, `tnt`, `falling`, `armorstands`, `frames`, `paintings`, `displays`, `all` (never players or tamed animals) |
| `//butcher [radius] [-a] [-p]` | Removes mobs (32 blocks); `-a` also animals, `-p` also named and tamed ones |

`//remove` and `//butcher` go into the history: `//undo` brings the entities back.

**The debug stick** (`//debugstick`) changes a block's state like the vanilla one, but Trowel handles it,
so it only needs `trowel.use`: left click picks the property, right click gives it the next value,
sneaking goes backwards; the action bar shows the property and its value. It works from afar like the
wand, stays inside the buildable area, leaves markers alone (unless `//markers edit`) and goes into
the history: `//undo` takes it back, and the clicks on the same block in a row are undone together.

---

## 12. Arceon tools

Roof, road, river and dashes follow the spline points.

| Command | Effect |
|---------|--------|
| `//roof <pattern> <width> [height]` | Gable roof. `-n` irregular, `-d` goes down, `-b` hipped ends, `-h` hollow, `-p` straight |
| `//road <pattern> <width> [thickness]` | A road that stays flat. `-n`, `-d` down to the ground, `-p` |
| `//river <pattern> <start depth> <end depth> [slope]` | Carves a bed and fills it (`water`, `snow_block`...) |
| `//dashes <pattern> <dash> <gap> [width] [-d]` | Dotted line |
| `//smear <distance> [direction] [-r]` | Stretches the selection like a trail |
| `//revolve <copies> [start] [end] [height] [-r]` | Copies in a crown or a spiral around you; `-r` turns the other way |
| `//resize <scale> [-i]` | Enlarges or shrinks the selection; `-i` also writes its air |
| `//colorreplace <color> <color> [-b] [-g]` | Changes a color (wool, concrete, terracotta, glass...) |
| `//shadow <pattern>` | Paints the shadow the build casts, seen from you |
| `//smoothsnow [smoothness] [mask] [pattern] [thickness] [-o]` | Smooth layered snow; `-o` only on the mask |
| `//ocean <level> [pattern]` | Fills the air up to the level |
| `//spiralstairs <pattern> <radius> <height> [turns] [core]` | Spiral staircase |
| `//text <pattern> <size> <text>`, `//font [font]` | Writes in blocks on the aimed block |
| `//loft frame`, `//loft point`, `//loft remove`, `//loft clear`, `//loft set <pattern>` | Surface stretched between frames of points (hulls, vaults): new frame, add the aimed block, remove the last point, clear, place. `-o` outlines, `-c` closes, `-d` goes down, `-p` faceted |

---

### Navigation

| Command | Effect |
|---------|--------|
| `//jumpto` | Teleports onto the aimed block, from afar. Alias `//j` |
| `//thru` | Passes through the wall in front of you (or the floor, the ceiling) |
| `//ascend [levels]`, `//descend [levels]` | Next floor above, below |
| `//ceil [clearance]` | Up under the ceiling, on a glass block |
| `//navwand` | The compass: left click `//jumpto`, right click `//thru` |

Teleports stay inside the buildable area.

---

## 13. Clipboard and moving

| Command | Effect |
|---------|--------|
| `//copy [-e]`, `//cut [-e]` | Copies around your feet, markers and block contents (signs, chests, banners, heads) included; `-e` also takes the entities (item frames, armor stands, displays, paintings...), `//cut -e` removes them. `//paste` puts them back, `//undo` takes them away |
| `//paste [-a] [-o] [-s]` | Pastes at your feet; `-a` without air, `-o` at the original place, `-s` selects |
| `//rotate <degrees> [-r]`, `//flip [direction]` | Rotates the clipboard by any angle (40, 77...), flips (marker settings too); fences, panes and walls reconnect after a free angle, computed off the main thread; `-r` raw, without polishing details |
| `//clearclipboard` | Empties the clipboard |
| `//clipboard [list]`, `//clipboard use <n\|name>`, `//clipboard save <name>`, `//clipboard drop <n\|name>` | The 8 previous copies stay at hand, and up to 10 named ones: list, take one back, name the current one, drop one. Alias `//cb` |
| `//move <n> [direction]` | Moves the selection and its content (only the shape of a round, polygon or convex selection, which follows); `me` moves it exactly where you look, at any angle (the look direction times `n`, rounded to whole blocks) |
| `//stack <count> [direction] [-a]` | Repeats the selection (its shape); `-a` without air |

### The schematic library

Clipboards saved under a name, **shared between players**, markers and settings included: it is
also how markers travel between areas, even days later. Each one has a **thumbnail**, a colored
top view, shown on hover.

| Command | Effect |
|---------|--------|
| `//schem save <name> [-p] [-c] [-e]` | Saves the current selection (`-c`: the clipboard instead, `-p`: private, `-e`: with its entities) |
| `//schem load <name>` | Loads it back into the clipboard, then `//paste` |
| `//schem list [search\|page]` | The library, click to load. Aliases `//schematic`, `//lib` |
| `//schem info <name>`, `//schem delete <name>` | Thumbnail and details; delete (author only) |
| `//schem download <name> [schem\|litematic\|raw]` | A link to download it, valid 10 minutes: `schem` (default) a WorldEdit `.schem` (Sponge v3, also read by FAWE and Axiom), `litematic` a `.litematic` for Litematica, `raw` Trowel's own `.tsch`. Block contents and entities are in all three, markers only in `raw` |
| `//schem upload <name> [-p]` | Admins (`trowel.library.admin`): a link to a page that sends a `.schem` (WorldEdit, versions 1 to 3) or a `.tsch` from your computer into the library under that name; works once, 10 minutes, 32 MB at most. Blocks unknown to this version become air |
| `//schem import <file> <name> [-p]` | Admins: same from a `.schem` or `.tsch` file put in `plugins/Trowel/import/` on the server |

Downloads and uploads need `download.port` (see [Configuration](#configuration-pluginstrowelconfigyml)).

**Importing is for admins only.** A `.schem` or `.tsch` made elsewhere can hold anything a world
can: command blocks with their command, spawners of any mob, primed TNT, signs that run a command
on click, items with any enchantment, thousands of entities. Trowel does not filter that content,
so only `trowel.library.admin` (op by default) brings files in, and an upload is checked again when
the file arrives. Everyone with `trowel.use` keeps `save`, `load`, `list`, `info`, `download` and
`delete` (their own). With the Axiom mod, `axiom.can_import_blocks` (part of `axiom.default`) is
likewise only given to `trowel.library.admin`, so the mod's file menu and blueprint import stay off
for other players; this one is enforced by the mod, and what Axiom places is still cleaned by its
own NBT filter on the server.

The **Library** window (G key) shows schematics with their thumbnail as a tooltip.

---

## 14. Brushes

A brush is an item that keeps its settings. `//brushes` (or the Brushes window) to pick one.

| Gesture | Effect |
|---------|--------|
| Right click | Paint |
| Sneak + right click | Paint on the aimed face |
| Left click | Open its settings (radius, pattern, mask, chance, falloff...) |

| Brush | Effect |
|-------|--------|
| Ball, Cylinder, Cube, Disc, Ring | Fills the shape |
| Paint, Splatter, Bucket, Fracture | Recolors the surface, in patches, by area, the edges |
| Overlay, Underlay, Scatter | The top layers, those just below, grass and flowers |
| Raise, Lower, Flatten, Smooth | Relief (Flatten: fill, cut or both) |
| Erode, Blend | Eats away or fills; each block takes its neighbours' material |
| Blob, Boulder, Spike | Organic rock, faceted rock, spike coming out of a wall |
| Drain, Fill down, Shell | Removes water; fills under blocks; hollows |
| Snow pile, Extrude, Stamp | Snow pile; extends a face; places the clipboard |
| Ivy | Vines (or lichen, leaves) starting from walls and hanging under overhangs |
| Stalactites | Under ceilings, and more rarely stalagmites; in `pointed_dripstone`, the thickness follows the real game |
| Cracks | Cracks winding over the surface, carved (`air`) or repainted, to the chosen depth |
| Scree | Stones rolling down slopes and piling up at the bottom |
| Loft | Right click adds the aimed block to the loft frame, sneak opens a new frame; left click to stretch the surface |
| Tree | A tree of the chosen species where you aim; the size is its height |

Brushes aim through grass, flowers and other plants you can walk through, onto the ground under
them. A stroke made while an operation is still running waits for it and runs right after, instead
of being dropped.

`//brush <type> [radius] [pattern]` gives a brush; `//brush size|mask|pattern|type <value>` tunes
the one in hand. A gradient in a brush: pattern `#gradient[##magma][y]`.

---

## 15. History, progress, limits

| Command | Effect |
|---------|--------|
| `//undo [n]`, `//redo [n]` | Undoes, redoes (marker settings included); past the memory history, the older operations come back from disk |
| `//history [page]` | The latest operations: [up to here] or [only this one], on click |
| `//undo only <n>` | Undoes only the n-th; blocks touched since then stay as they are |
| `//undo sel [n]` | Undoes the last n operations, but only inside the selection |
| `//undo brush` | Undoes the last gesture of the brush in hand, even if others followed |
| `//cancel` | Stops the running operation |
| `//markers [protect\|edit]` | Protects (default) or not the markers |
| `//noclip [on\|off]` | Walk and fly through blocks in creative: spectator while a block is in the way, creative again once out |
| `//physics [on\|off]` | Off: blocks you place or break by hand no longer update their neighbours; sand, gravel and other gravity blocks you place stay in the air until broken. Only where you may build, like `//noclip` |
| `//flyspeed <1-10\|reset>`, `//walkspeed <1-10\|reset>` | Flying, walking speed: 1 is vanilla, 10 the fastest (decimals work), `reset` goes back to vanilla |
| `//coedit [show\|share] [on\|off]` | See the selection of other builders in the same world while they hold a Trowel tool (off by default), show yours (on by default) |
| `//axiom` | State of the Axiom support for you |
| `//menu`, `//help` | The G-key window; every command, clickable |
| `/trowel limits [player]` | Your limits per operation (another player's with `trowel.reload`) |
| `/trowel reload` | Reads `config.yml` again (`trowel.reload`, works from the console) |

- **Computing runs in the background**, only placing runs on the server thread. A **subtitle**
  shows the progress: stage, percentage, blocks found, time.
- `//cancel` stops computing without placing anything, or the placing in progress (what is
  already placed can still be undone with `//undo`).
- If computing **fails** (area too large, memory, invalid expression), the subtitle shows it, the
  reason is in chat, nothing is placed, and you can start again right away.
- Nothing is placed **outside the buildable area** set by the host plugin; the number of dropped
  blocks is reported.
- **Placing is shared**: every running operation places in the same line, the
  `performance.blocks-per-tick` budget split between them (`shared-budget`), and the budget shrinks
  while the server is behind (`lag-slowdown`, from 30 ms a tick by default). The subtitle says when
  several place at once or when it slowed down.
- **History**: the last `limits.undo-steps` operations stay in memory, older ones go to disk
  (`limits.disk-undo-steps`), and the history of a player who left goes there too: `//undo`
  reads it back, even after a restart. `//history` says how many wait on disk.
- An operation has a **block limit** (`limits.max-blocks`, 50,000 by default, or
  `trowel.limit.<n>`); `/trowel limits` shows yours.
- **Markers** are never overwritten, unless after `//markers edit`.

### WorldEditCUI

Players with the WorldEditCUI mod see their Trowel selection drawn by it: box, polygon, cylinder
and sphere (a convex selection shows as its box). Nothing to set up; when WorldEdit or FAWE is
installed, Trowel leaves the channel to them.

### Axiom

The server side of the Axiom mod is built into Trowel: the code of AxiomPaper 6.0.1 for
Minecraft 26.2 (MIT license, `com.moulberry.axiom`), run by Trowel instead of as a plugin of its
own. Its settings, blueprints and heightmaps live in `plugins/Trowel/axiom/` (copied once from
`plugins/AxiomPaper/` if there is one), `/axiompaperdebug` and `/axiompapermigrateconfig` work as
before, and so do its LuckPerms, CoreProtect, ViaVersion, WorldGuard and PlotSquared support.
`axiom.protocol-version` is the Axiom API version announced to the mod: raising it lets a newer
mod in as long as Axiom did not change its packets.

If the AxiomPaper plugin is installed anyway, it wins: the built-in copy stays off and Trowel
hooks into the plugin instead. Either way the Axiom mod works only where Trowel does:

- the Axiom permission (`axiom.permission`) is only granted to players with `trowel.axiom`
  (everyone by default) while they may build, and removed as soon as they leave;
- except `axiom.can_import_blocks` (importing files), kept for `trowel.library.admin`;
- other Axiom permissions (`axiom.entity.*`, `axiom.blueprint.*`, ... from your permission
  plugin) still apply, inside the same area; `axiomadmin.bypass_region_checks` lifts
  Trowel's area checks as it lifts AxiomPaper's own;
- Trowel hooks into Axiom's protection hook, the one PlotSquared and WorldGuard use: Axiom only
  places and breaks inside the buildable area. Its world, game mode, teleport, time and entity
  actions are refused elsewhere.

---

## 16. Recipes

```
Bumpy rock tube          //spline noise ##grayscale 6 perlin(f:1.5,fo:3) 0.6
Cracked lava tube        //spline noise -##magma 6 cellular(cr:edge,f:1.2) 0.5
Tree trunk               //spline circle #local[##bark][perlin(y:0.1,f:0.4)] 6,3 -e round
Glass spring             //spline spring white_stained_glass 6
DNA with base pairs      see "Example: a DNA double helix" (section 6)
Twisted blades           //spline helix(B:4) ##glowblue 6
Loose stones             //spline stones(G:0.3,K:60) green_terracotta 6
Chain                    //spline chain iron_block 3
Braided rope             //spline rope ##brown 2
Suspension bridge        //catenary 12 4   then   //spline road(T:0.3) spruce_planks 2 -n horizontal
Roof                     //roof #noise[##deepslate][cells] 9 5 -b
River                    //river water 2 4 1.5 -n
Rock                     //g stone x*x+y*y+z*z<1-0.3*noise(x*3,y*3,z*3)
Textured cliff           //surface rockify 2 8   then   //texture ambient #existing ##stone
Basalt columns           //hexagonalize 4 0.4
Sign                     //font Serif   then   //text stone 16 Welcome
```

---

## 17. Cheat sheet

```
Selection    //wand  //pos1 //pos2  //expand  //contract  //next  //enc  //poly  //sel cyl|sphere|convex
Fill         //set  //replace  //walls  //overlay  //hollow  //setbiome
Shapes       //sphere  //cyl  //cone  //pyramid  //line  //rope  //arch
Splines      //point  //spline [shape] <pattern> [radii] [-t -r -s -e -n -q -p -h -c]
Expressions  //generate <pattern> <expression>  //deform <expression>  //functions
Terrain      //terrain  //heightmap  //noise  //carve  //roughen  //erode  //rivers  //ecoscatter  //snowdrift  //scatter  //flowfield
Sculpt       //smooth3d  //inflate  //surface  //voronoialize  //hexagonalize  //twist
Textures     //texture <type> <mask> <palette>
Arceon       //roof  //road  //river  //revolve  //resize  //shadow  //text  //loft
Brushes      //brushes  //brush <type>
History      //undo [n|only n|sel|brush]  //redo  //history  //cancel
Decor        //vines  //moss  //fill  //up  //debugstick  //tree  //forestgen
Cleanup      //drain  //fixwater  //fixlava  //remove  //butcher
Navigation   //jumpto  //thru  //ascend  //descend  //ceil  //navwand
Clipboards   //clipboard list|use|save|drop  //gsmask
Moving       //noclip  //physics  //flyspeed <1-10|reset>  //walkspeed <1-10|reset>
Library      //schem save|load|list|download|upload (admin)  //pattern save  //mask save  (@name)  //formula save ($name)  //palette edit
Admin        /trowel limits  /trowel reload
Help         //help [category|command]  //spline help  //texture help  //palette list  G key
```

---

## For plugin developers

Trowel publishes a `TrowelApi` service. Depend on it in `paper-plugin.yml`:

```yaml
dependencies:
  server:
    Trowel:
      load: BEFORE
      required: true
      join-classpath: true
```

and in Maven (after `./gradlew publishToMavenLocal` in Trowel):

```xml
<dependency>
    <groupId>com.stackmc</groupId>
    <artifactId>Trowel</artifactId>
    <version>1.0.0</version>
    <scope>provided</scope>
</dependency>
```

### Hosts: who builds where

A host decides, for the worlds it handles, who may use Trowel, inside which area, and how its
marker blocks are stored. Worlds no host handles use the default rules: the `trowel.use`
permission, no area limit, no markers.

```java
TrowelApi trowel = TrowelApi.get();
trowel.registerHost(this, new TrowelHost() {
    @Override
    public boolean handles(World world) {
        return world.getName().startsWith("plot_");
    }

    @Override
    public String denyEdit(Player player) {
        return isOwner(player) ? null : "This plot is not yours.";
    }

    @Override
    public Box bounds(World world) {
        return new Box(0, 0, 0, 127, 255, 127);
    }

    @Override
    public MarkerSupport markers() {
        return MarkerSupport.NONE;
    }

    @Override
    public void changed(World world, boolean markerParamsChanged) {
        markDirty(world);
    }
});
```

- `denyEdit` returns the reason shown to the player, or `null` to allow. It is asked before every
  operation, by the display and by the Axiom bridge.
- `bounds` crops every selection, operation, brush stroke and Axiom edit (`null`: whole world).
- `markers` lets Trowel move, copy, rotate and protect blocks that carry settings stored outside
  the world. Positions are packed with `Keys.pack(x, y, z)`. Methods without a world are called
  off the main thread.
- `changed` is called after Trowel placed blocks, to save or refresh.
- Hosts are asked in registration order; the first whose `handles` returns `true` wins. Call
  `unregisterHost(plugin)` when disabling.

### Other calls

| Method | Use |
|--------|-----|
| `wand()` | A fresh selection wand |
| `isTool(ItemStack)` | Whether an item is the wand or a brush |
| `selection(Player, World)` | The player's selection, cropped to the buildable area, or `null` |
| `clearSelection(Player)` | Clears it |
| `openMenu(Player)`, `openBrushes(Player)` | The G-key home window; the brush picker |
| `lockSpeeds(Player, boolean)` | `true` puts the player back to vanilla fly and walk speeds and refuses `//flyspeed` and `//walkspeed`; `false` gives back the speeds they chose. Celeste locks them during a game |
| `reload()` | Reads `config.yml` again |

Trowel items carry the persistent data key `trowel:tool` (and `trowel:brush` for brush settings).
