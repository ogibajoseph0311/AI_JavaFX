# AI_JavaFX — A Guided Tour of the Code

This document walks through `src/main/java/csc190/aijavafx/AI_JavaFX.java` from top
to bottom. It explains the JavaFX structures the program uses, shows how those
structures interact, and points out the design choices that keep the class
readable and maintainable.

The guide assumes you know basic Java (classes, methods, arrays, loops,
exceptions) but not necessarily JavaFX.

---

## Contents

1. [The big picture](#1-the-big-picture)
2. [Program lifecycle](#2-program-lifecycle)
3. [The scene graph](#3-the-scene-graph)
4. [JavaFX structure reference](#4-javafx-structure-reference)
5. [Drawing the grid](#5-drawing-the-grid)
6. [Building the HUD and hint](#6-building-the-hud-and-hint)
7. [The walk model](#7-the-walk-model)
8. [Animation with Timeline](#8-animation-with-timeline)
9. [Keyboard events](#9-keyboard-events)
10. [Trials, sessions, and orchestration](#10-trials-sessions-and-orchestration)
11. [Statistics and the Wilson interval](#11-statistics-and-the-wilson-interval)
12. [Terminal input and argument parsing](#12-terminal-input-and-argument-parsing)
13. [Design principles in practice](#13-design-principles-in-practice)
14. [How the pieces interact](#14-how-the-pieces-interact)
15. [Ideas for extending the program](#15-ideas-for-extending-the-program)
16. [Honest tradeoffs and possible refactors](#16-honest-tradeoffs-and-possible-refactors)
17. [Glossary](#17-glossary)
18. [Suggested reading order](#18-suggested-reading-order)

---

## 1. The big picture

The program has three broad responsibilities:

| Responsibility | Where it lives |
| --- | --- |
| Ask for input and validate it | `main`, `promptForGridSize`, `promptForRunCount`, `optionsFromArgs`, `parse*` |
| Own the state of the grid and the walk | `visited`, `column`, `row`, `steps`, the counters, `resetWalk`, `takeStep` |
| Build and update the visual scene | `buildGrid`, `buildHud`, `buildHint`, `start`, `drawSegment`, label updates |
| Orchestrate repeated trials and animation | `Timeline`, `PauseTransition`, `startNextTrial`, `finishWalk`, `finishSession` |

Those responsibilities are not fully separated into different classes — this is
a single-class project on purpose — but they are separated into small methods
with clear names. That is the first design idea to notice: **you do not need
many classes to write organized code, but you do need small, focused methods.**

A useful mental model is:

```text
Terminal / main thread        JavaFX Application Thread
──────────────────────        ──────────────────────────
read size and runs            build the scene graph
validate input                animate one step per tick
launch(...)          ───────► handle key presses
                              update labels
                              print results to stdout
```

The terminal work happens **before** `launch` and therefore before the JavaFX
runtime starts. The animation and key handling happen **after** `launch`, on
the JavaFX Application Thread.

---

## 2. Program lifecycle

### 2.1 `main`

```java
public static void main(String[] args) {
    printBanner();

    Options options = optionsFromArgs(args);

    int size;
    if (options.gridSize() > 0) {
        size = options.gridSize();
        System.out.println("Using grid size " + size + " from the command line.");
    } else {
        size = promptForGridSize();
    }

    int runs;
    if (options.runs() > 0) {
        runs = options.runs();
        System.out.println("Using " + runs + " run" + (runs == 1 ? "" : "s")
                + " from the command line.");
    } else {
        runs = promptForRunCount();
    }

    System.out.printf("%nRunning %d trial%s on a %d x %d grid...%n",
            runs, runs == 1 ? "" : "s", size, size);
    launch(Integer.toString(size), Integer.toString(runs));
}
```

What to notice:

- `main` is still a normal Java entry point. It collects configuration and
  then hands control to `Application.launch`.
- The command-line values are optional. If they are absent (`0` is used as the
  "absent" sentinel), the program prompts interactively.
- `launch` is a **varargs** method: every string after the first is available
  later through `getParameters().getRaw()`.
- `main` blocks inside `launch` until the JavaFX application exits.

### 2.2 `start`

```java
@Override
public void start(Stage stage) {
    List<String> parameters = getParameters().getRaw();
    Integer parsedSize = parameters.isEmpty() ? null : parseGridSize(parameters.get(0));
    gridSize = parsedSize != null ? parsedSize : DEFAULT_GRID_SIZE;
    ...
}
```

`start` is the JavaFX equivalent of "now build the UI". It runs on the JavaFX
Application Thread after the runtime has created the primary `Stage`.

Key points:

- Parameters are validated **again**, because `start` can be called even if the
  strings came from somewhere other than `main` (for example, a test or a
  different launcher). Never trust external input just because you validated it
  once.
- `cellSize` is computed once:

  ```java
  cellSize = (double) GRID_PIXELS / gridSize;
  ```

  The cast to `double` is essential. Without it, integer division would throw
  away the fractional part and distort the grid.

- The scene is built, the stage is shown, and only then is the first trial
  started:

  ```java
  stage.show();
  startNextTrial();
  ```

  Starting after `show()` means the first animation step is not lost while the
  window is still being mapped.

### 2.3 Why terminal input is not inside `start`

`start` runs on the JavaFX Application Thread. Calling `System.in.readLine()`
there would block that thread, freezing the UI before it even appears. By
reading input in `main`, the program blocks the ordinary main thread instead,
and the JavaFX thread is only started once all configuration is known.

This is a small but important example of **thread-awareness** in GUI code.

---

## 3. The scene graph

JavaFX renders a tree of `Node` objects. The tree for this program looks like
this:

```text
Stage
└── Scene                             760 x 760, fill #0b1220
    └── StackPane root                fills the scene, dark background
        ├── Pane canvas               760 x 760
        │   ├── Pane gridLayer        transparent, mouse-transparent
        │   │   ├── Line ...          interior vertical lines
        │   │   ├── Line ...          interior horizontal lines
        │   │   └── Rectangle         outer window border
        │   └── Pane pathLayer        transparent, mouse-transparent
        │       ├── Circle startDot   start marker
        │       ├── Line ...          one segment per step
        │       └── Circle head       moving position marker
        ├── VBox hud                  top-left overlay, margin 14
        │   ├── Label title
        │   ├── Label gridLabel
        │   ├── Label trialLabel
        │   ├── Label progressLabel
        │   └── Label statsLabel
        └── Label hint                bottom-right overlay
```

### 3.1 Why a `StackPane` at the root?

`StackPane` layers its children on top of one another. That is exactly what an
overlay HUD needs:

- `canvas` is the background drawing surface.
- `hud` floats over the canvas, aligned to the top-left.
- `hint` floats over the canvas, aligned to the bottom-right.

```java
StackPane root = new StackPane(canvas, hud, hint);
...
StackPane.setAlignment(hud, Pos.TOP_LEFT);
StackPane.setMargin(hud, new Insets(14));
StackPane.setAlignment(hint, Pos.BOTTOM_RIGHT);
StackPane.setMargin(hint, new Insets(14));
```

`StackPane.setAlignment` is a static layout-constraint method: it stores a
property on the child node that the parent reads during layout. `setMargin`
works the same way. This is a common JavaFX pattern: **the parent controls the
layout, and constraints are attached to the children.**

### 3.2 Why nested panes?

The canvas contains two panes, each with a separate job:

- `gridLayer` never changes after startup.
- `pathLayer` is cleared and redrawn for every trial.

Keeping them separate means `pathLayer.getChildren().clear()` cannot erase the
grid. It also avoids re-creating hundreds of grid lines for every run.

This is **separation of concerns at the scene-graph level**. The visual
structure mirrors the conceptual structure.

### 3.3 Z-order

In a JavaFX `Pane`, children are painted in list order: the first child is at
the back, the last child is at the front. That is why:

```java
canvas.getChildren().addAll(gridLayer, pathLayer);
```

puts the path above the grid. During the walk, the head marker is repeatedly
raised:

```java
head.toFront();
```

`toFront()` moves the node to the end of its parent's child list, so it paints
over older segments and over the end ring.

### 3.4 `mouseTransparent`

All three drawing/HUD layers set `setMouseTransparent(true)`. This means they
do not receive mouse events. The keyboard handler lives on the `Scene`, so
mouse transparency does not affect the controls; it simply prevents invisible
panes from stealing clicks.

### 3.5 Sizing rules

The canvas is pinned to a fixed size:

```java
canvas.setMinSize(GRID_PIXELS, GRID_PIXELS);
canvas.setPrefSize(GRID_PIXELS, GRID_PIXELS);
canvas.setMaxSize(GRID_PIXELS, GRID_PIXELS);
```

`min`, `pref`, and `max` are the three sizing hints JavaFX layout panes use.
Setting all three to the same value makes the canvas effectively fixed. The
stage is also non-resizable:

```java
stage.setResizable(false);
```

That combination guarantees the outer grid rectangle coincides with the window
border, which is where the walk is supposed to stop.

### 3.6 Backgrounds, borders, and padding

The HUD and hint are styled programmatically rather than with CSS:

```java
hud.setPadding(new Insets(10, 14, 10, 14));
hud.setBackground(new Background(new BackgroundFill(
        Color.web("#0f172a", 0.88), new CornerRadii(10), Insets.EMPTY)));
hud.setBorder(new Border(new BorderStroke(
        Color.web("#334155"), BorderStrokeStyle.SOLID,
        new CornerRadii(10), new BorderWidths(1))));
```

- `Insets` is top/right/bottom/left spacing.
- `BackgroundFill` combines a paint, corner radii, and insets.
- `BorderStroke` combines a paint, a stroke style, corner radii, and widths.
- `Region.USE_PREF_SIZE` (used just below) tells the parent "do not stretch
  me; use my preferred size".

```java
hud.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
```

Without that line, a `StackPane` would stretch the HUD to fill the whole
window, and its rounded background would cover the entire scene.

### 3.7 The modena stylesheet surprise

The scene is created with a dark fill:

```java
Scene scene = new Scene(root, GRID_PIXELS, GRID_PIXELS, Color.web("#0b1220"));
```

but the root also sets its own background:

```java
root.setBackground(new Background(new BackgroundFill(
        Color.web("#0b1220"), CornerRadii.EMPTY, Insets.EMPTY)));
```

Why both? JavaFX's default `modena.css` stylesheet gives the scene root a light
gray background. The root paints over the scene fill, so the `Scene` fill alone
would not be visible. Setting the root background explicitly is the reliable
fix. The comment in the code records this reasoning.

This is a good example of a comment that explains **why**, not **what**.

---

## 4. JavaFX structure reference

This section is a quick reference for every JavaFX type used in the program.

### 4.1 Application shell

| Type | Role in this program |
| --- | --- |
| `Application` | Base class for the JavaFX entry point. Subclassing it gives you `launch()` and the overridable `start(Stage)`. |
| `Stage` | The top-level window. The program sets its title, disables resizing, attaches a `Scene`, and calls `show()`. |
| `Scene` | The container for the scene graph. It also owns the keyboard handler and the default fill color. |
| `Platform` | Static access to the JavaFX runtime. `Platform.exit()` asks the runtime to shut down. |

```java
stage.setTitle("AI_JavaFX - Self-Avoiding Random Walk (...)");
stage.setResizable(false);
stage.setScene(scene);
stage.show();
```

The lifecycle is:

```text
main()
  └── Application.launch(...)
        ├── JavaFX runtime starts
        ├── Stage is created
        ├── start(stage) is called on the FX thread
        └── ... application runs ...
              └── last window closes or Platform.exit()
                    └── launch returns and the JVM exits
```

### 4.2 Layout containers

| Type | Role in this program |
| --- | --- |
| `StackPane` | Root container. Layers the canvas, HUD, and hint on top of each other. |
| `Pane` | Plain absolute-positioning container. Used for the canvas, grid layer, and path layer. |
| `VBox` | Vertical stack of labels in the HUD. |
| `Region` | Base class for resizable UI regions. Used only for `Region.USE_PREF_SIZE`. |
| `Pos` | Enum for alignment, e.g. `Pos.TOP_LEFT`. |
| `Insets` | Top/right/bottom/left spacing values. |

A `Pane` does not arrange children in rows or columns. Children keep their
layout coordinates (which default to `0,0`), and shapes use their own
coordinates. That is why the grid and path drawing can use absolute pixel
positions:

```java
Line vertical = new Line(position, 0, position, GRID_PIXELS);
```

`VBox` is the opposite: it positions its children automatically, one below the
other, with a fixed gap:

```java
VBox hud = new VBox(2, title, gridLabel, trialLabel, progressLabel, statsLabel);
```

The `2` is the vertical spacing in pixels.

### 4.3 Labels and text

| Type | Role in this program |
| --- | --- |
| `Label` | Displays the HUD text and the control hint. |
| `Font` | Creates font instances. |
| `FontWeight` | Selects normal or bold. |

```java
Label title = new Label("AI_JavaFX");
title.setFont(Font.font("System", FontWeight.BOLD, 16));
title.setTextFill(Color.web("#f8fafc"));
```

Labels are used instead of drawing text on a canvas because they participate in
layout, wrap automatically if needed, and can be restyled without redrawing.

Only the labels that change at runtime are stored in fields:

```java
private Label progressLabel;
private Label trialLabel;
private Label statsLabel;
```

The title and grid label are local variables because they are set once and
never updated. **Do not promote something to a field unless another method
needs it.**

### 4.4 Shapes

| Type | Role in this program |
| --- | --- |
| `Line` | Grid lines and walk segments. |
| `Circle` | Start marker, moving head, and final end ring. |
| `Rectangle` | Outer border of the grid/window. |
| `StrokeLineCap` | Rounds the ends of walk segments. |

```java
Line segment = new Line(
        vertexX(fromColumn), vertexY(fromRow),
        vertexX(toColumn), vertexY(toRow));
segment.setStroke(pathColor(steps));
segment.setStrokeWidth(pathWidth());
segment.setStrokeLineCap(StrokeLineCap.ROUND);
pathLayer.getChildren().add(segment);
```

Shapes are nodes, so adding one to a pane's child list makes it visible. They
are also lightweight compared with controls, which is why the path and grid are
built from shapes rather than thousands of labels.

### 4.5 Paint, color, and effects

| Type | Role in this program |
| --- | --- |
| `Color` | All colors, including `Color.web(...)` and `Color.hsb(...)`. |
| `DropShadow` | Glow behind the moving head and the final marker. |

```java
head.setEffect(new DropShadow(14, Color.web("#22d3ee")));
```

`Color.web("#0b1220")` parses a CSS-style hex color. The two-argument form adds
opacity:

```java
Color.web("#0f172a", 0.88)
```

`Color.hsb(hue, saturation, brightness)` is convenient for generating a smooth
color gradient:

```java
private Color pathColor(int step) {
    double span = Math.max(24.0, gridSize * 2.5);
    double amount = Math.min(1.0, step / span);
    return Color.hsb(192 + 85 * amount, 0.80, 1.0);
}
```

The hue moves from 192° (cyan) toward 277° (violet) as the walk gets longer.
The `span` scales with the grid so the gradient feels similar on small and
large grids.

### 4.6 Animation

| Type | Role in this program |
| --- | --- |
| `Timeline` | Fires one `takeStep()` call per key frame. |
| `KeyFrame` | Describes "after this much time, run this handler". |
| `Duration` | A time value, e.g. `Duration.millis(170)`. |
| `PauseTransition` | A one-shot delay used between trials. |
| `Animation.Status` | `RUNNING`, `PAUSED`, or `STOPPED`; used by the pause logic. |

```java
timeline = new Timeline(new KeyFrame(Duration.millis(stepDelay), event -> takeStep()));
timeline.setCycleCount(Animation.INDEFINITE);
timeline.setDelay(Duration.millis(startDelay));
timeline.play();
```

Key ideas:

- A `Timeline` is **not a thread**. Its handlers run on the JavaFX Application
  Thread, interleaved with rendering and input events.
- `setCycleCount(Animation.INDEFINITE)` means "repeat forever until stopped".
- `setDelay` delays the first key frame after `play()`.
- `Timeline` is ideal for discrete, evenly spaced steps. If you needed work on
  every rendered frame, `AnimationTimer` would be a better fit.

### 4.7 Input

| Type | Role in this program |
| --- | --- |
| `KeyCode` | Enum of key names such as `SPACE`, `R`, `ESCAPE`. |
| `Scene.setOnKeyPressed` | Registers the keyboard handler. |

```java
scene.setOnKeyPressed(event -> {
    if (event.getCode() == KeyCode.SPACE) {
        togglePause();
    } else if (event.getCode() == KeyCode.R) {
        restartSession();
    } else if (event.getCode() == KeyCode.ESCAPE) {
        Platform.exit();
    }
});
```

The handler is attached to the `Scene`, so it receives key presses regardless
of which node has focus.

---

## 5. Drawing the grid

```java
private Pane buildGrid() {
    Pane layer = new Pane();
    layer.setMouseTransparent(true);

    Color lineColor = Color.web("#4b5f80");
    double lineWidth = Math.max(0.75, Math.min(1.4, cellSize * 0.025));

    for (int i = 1; i < gridSize; i++) {
        double position = i * cellSize;

        Line vertical = new Line(position, 0, position, GRID_PIXELS);
        vertical.setStroke(lineColor);
        vertical.setStrokeWidth(lineWidth);

        Line horizontal = new Line(0, position, GRID_PIXELS, position);
        horizontal.setStroke(lineColor);
        horizontal.setStrokeWidth(lineWidth);

        layer.getChildren().addAll(vertical, horizontal);
    }

    Rectangle border = new Rectangle(0.85, 0.85, GRID_PIXELS - 1.7, GRID_PIXELS - 1.7);
    border.setFill(Color.TRANSPARENT);
    border.setStroke(Color.web("#8aa0bd"));
    border.setStrokeWidth(1.75);
    layer.getChildren().add(border);

    return layer;
}
```

### 5.1 Grid math

A grid with `n` cells per side has `n + 1` grid lines in each direction. The
loop runs from `1` to `n - 1`, which draws the **interior** lines. The outer
lines are drawn by the `Rectangle` instead.

For a cell index `i`, the pixel position is:

```text
position = i * cellSize
```

because `cellSize` is the pixel width of one cell.

### 5.2 Why the border rectangle is offset

A stroke is centered on the geometric outline. If the rectangle were placed at
exactly `(0, 0, 760, 760)`, half of its 1.75-pixel stroke would be clipped by
the scene edge. Offsetting it by `0.85` and shrinking it by `1.7` keeps the
stroke almost entirely inside the visible area.

The magic values look arbitrary, but they are local visual tuning for a single
shape. The comment explains the intent.

### 5.3 Clamped sizes

```java
double lineWidth = Math.max(0.75, Math.min(1.4, cellSize * 0.025));
```

The line width scales with the cell size but is clamped:

- On a 100 × 100 grid, `cellSize` is 7.6 px, so the raw value would be tiny.
  The lower clamp keeps the lines visible.
- On a 2 × 2 grid, `cellSize` is 380 px, so the raw value would be huge. The
  upper clamp keeps the grid from looking heavy.

The same pattern appears in `pathWidth()` and `markerRadius()`. This is a small
example of **defensive visual design**: the program behaves sensibly across the
entire allowed input range, not just the default value.

---

## 6. Building the HUD and hint

`buildHud()` constructs a `VBox` of five labels. The method returns the
finished container and stores only the labels that later change.

```java
trialLabel = new Label("Trial 1 of " + totalRuns);
progressLabel = new Label(progressText());
statsLabel = new Label();
```

The other two labels are local:

```java
Label title = new Label("AI_JavaFX");
Label gridLabel = new Label(gridSize + " x " + gridSize + " cells  ·  "
        + (gridSize + 1) + " x " + (gridSize + 1) + " intersections");
```

This is **encapsulation through scope**: if a value only needs to exist during
construction, keep it local. If other methods need to update it, make it a
field. That keeps the class's mutable surface smaller.

`buildHint()` follows the same idea for a single static label.

Both methods return the node they build instead of adding it to a parent
themselves. That makes them easy to reuse and test:

```java
VBox hud = buildHud();
Label hint = buildHint();
```

The caller decides where the pieces go.

---

## 7. The walk model

### 7.1 Grid vs. intersections

The program distinguishes two coordinate systems:

- **Cell coordinates**: `0 .. gridSize - 1`, used to describe cells.
- **Intersection coordinates**: `0 .. gridSize`, used to describe the points
  where grid lines meet.

An `n × n` cell grid has `(n + 1) × (n + 1)` intersections. The walk moves
between intersections along cell borders. That is why:

```java
private boolean[][] visited;
...
visited = new boolean[gridSize + 1][gridSize + 1];
```

The extra `+ 1` is not arbitrary; it is the number of grid lines.

### 7.2 State fields

```java
private boolean[][] visited;
private int column;
private int row;
private int steps;
private boolean finished;
private boolean paused;
private boolean sessionDone;
```

The important invariants are:

- `visited[column][row]` is always `true` for the current position.
- `steps` is the number of edges drawn so far.
- `steps + 1` is the number of visited intersections.
- When `finished` is `true`, no further moves are allowed for this walk.
- `sessionDone` means every requested trial has completed.

Separating `finished` (this walk) from `sessionDone` (all walks) prevents a
common bug: accidentally restarting or pausing after the whole batch is over.

### 7.3 Starting a walk

```java
private void resetWalk() {
    visited = new boolean[gridSize + 1][gridSize + 1];
    column = gridSize / 2;
    row = gridSize / 2;
    steps = 0;
    finished = false;
    paused = false;
    finishReason = "";
    visited[column][row] = true;

    pathLayer.getChildren().clear();
    ...
}
```

`gridSize / 2` is integer division, so it picks the center cell for odd sizes
and the lower-right of the four center cells for even sizes. Both are valid
starting points.

`pathLayer.getChildren().clear()` removes the previous walk's shapes. Because
the grid lives in a different pane, the grid survives.

### 7.4 One step

```java
private void takeStep() {
    if (finished || paused) {
        return;
    }

    if (isWindowBorder(column, row)) {
        finishWalk(true, "reached the window border");
        return;
    }

    List<int[]> options = new ArrayList<>(4);
    addOption(options, column + 1, row);
    addOption(options, column - 1, row);
    addOption(options, column, row + 1);
    addOption(options, column, row - 1);

    if (options.isEmpty()) {
        finishWalk(false, "dead end - no unvisited paths remain");
        return;
    }

    int previousColumn = column;
    int previousRow = row;

    int[] next = options.get(random.nextInt(options.size()));
    column = next[0];
    row = next[1];
    visited[column][row] = true;
    steps++;

    drawSegment(previousColumn, previousRow, column, row);

    head.setCenterX(vertexX(column));
    head.setCenterY(vertexY(row));
    head.setStroke(pathColor(steps));
    head.toFront();

    if (isWindowBorder(column, row)) {
        finishWalk(true, "reached the window border");
    } else {
        progressLabel.setText(progressText());
    }
}
```

The method reads as a sequence of decisions:

1. **Guard**: stop if the walk is over or paused.
2. **Termination check**: if already on the border, finish.
3. **Generate legal moves**: call `addOption` for all four neighbors.
4. **Dead-end check**: if none are legal, finish.
5. **Choose** one uniformly at random.
6. **Update** the model and the view.
7. **Check termination again** after moving.
8. **Update progress** if the walk continues.

The early `return` statements are **guard clauses**. They keep the main path of
the method unindented and make each stopping condition obvious.

### 7.5 Legal moves

```java
private void addOption(List<int[]> options, int nextColumn, int nextRow) {
    if (nextColumn < 0 || nextColumn > gridSize || nextRow < 0 || nextRow > gridSize) {
        return;
    }
    if (!visited[nextColumn][nextRow]) {
        options.add(new int[] { nextColumn, nextRow });
    }
}
```

Two checks:

- Stay inside the `0 .. gridSize` range.
- Reject intersections that have already been visited.

The result is a self-avoiding walk: the current vertex is never revisited.

`int[] { column, row }` is a compact way to store a point. It is fast and
allocation-light, but it is not self-documenting: `next[0]` and `next[1]` do
not say which is which. Section 16 discusses a `record Point(int column, int
row)` alternative.

### 7.6 Termination

There are exactly two ways a walk ends:

| Condition | `reachedBorder` | Reason string |
| --- | --- | --- |
| The current intersection is on the outer edge | `true` | `"reached the window border"` |
| No unvisited neighbor remains | `false` | `"dead end - no unvisited paths remain"` |

```java
private boolean isWindowBorder(int c, int r) {
    return c == 0 || r == 0 || c == gridSize || r == gridSize;
}
```

This helper is **pure**: it depends only on its arguments and returns a value
without changing anything. Pure helpers are easy to reason about and easy to
test.

### 7.7 Pixel coordinates

```java
private double vertexX(int c) {
    return c * cellSize;
}

private double vertexY(int r) {
    return r * cellSize;
}
```

Because the origin is at the top-left of the pane, intersection `(0, 0)` is the
top-left corner and `(gridSize, gridSize)` is the bottom-right corner. The
helper methods keep the conversion in one place; if the drawing area ever
gained a margin, only these methods would need to change.

---

## 8. Animation with Timeline

### 8.1 Creating a timeline per trial

```java
int stepDelay = currentRun == 1 ? STEP_DELAY_MS : FAST_STEP_DELAY_MS;
int startDelay = currentRun == 1 ? START_DELAY_MS : 120;

timeline = new Timeline(new KeyFrame(Duration.millis(stepDelay), event -> takeStep()));
timeline.setCycleCount(Animation.INDEFINITE);
timeline.setDelay(Duration.millis(startDelay));
timeline.play();
```

A fresh `Timeline` is created for each trial. Why?

- Different trials need different speeds.
- A finished timeline cannot be reused without resetting key frames.
- The old timeline is stopped and becomes eligible for garbage collection.

This is simpler and less error-prone than mutating one long-lived timeline.

### 8.2 First run vs. later runs

The first walk is animated at 170 ms per step so it is easy to watch. Later
walks use 12 ms per step so a batch of 100 trials does not take forever.

This is a deliberate UX tradeoff: **show the process once, then prioritize
throughput.** The constants are named and documented at the top of the class.

### 8.3 The intermission

```java
intermission = new PauseTransition(Duration.millis(BETWEEN_RUNS_MS));
intermission.setOnFinished(event -> startNextTrial());
```

`PauseTransition` is an animation that does nothing for a fixed duration and
then fires `onFinished`. It is perfect for "wait a moment, then start the next
trial". Using a `PauseTransition` instead of `Thread.sleep` is important:
`Thread.sleep` would block the JavaFX thread and freeze the window.

### 8.4 Pausing and resuming

```java
if (timeline != null && timeline.getStatus() == Animation.Status.RUNNING) {
    timeline.pause();
}
```

The program checks `Animation.Status` before pausing or resuming. This avoids
calling `pause()` on a stopped timeline or `play()` on one that is already
running. It also lets the same `SPACE` handler work during a walk and during
the intermission.

The `paused` boolean is a second layer of defense: even if a timeline tick
somehow arrives while paused, `takeStep` returns immediately.

### 8.5 Why not a loop with `sleep`?

A naive implementation might look like:

```java
while (!finished) {
    takeStep();
    Thread.sleep(170);
}
```

That would block the JavaFX Application Thread. The window could not repaint,
key presses would not be handled, and the animation would not appear until the
loop finished. `Timeline` solves this by scheduling work between frames instead
of blocking.

---

## 9. Keyboard events

The handler is registered on the scene:

```java
scene.setOnKeyPressed(event -> {
    if (event.getCode() == KeyCode.SPACE) {
        togglePause();
    } else if (event.getCode() == KeyCode.R) {
        restartSession();
    } else if (event.getCode() == KeyCode.ESCAPE) {
        Platform.exit();
    }
});
```

| Key | Effect | Method |
| --- | --- | --- |
| `SPACE` | Pause or resume the walk/intermission | `togglePause` |
| `R` | Repeat the whole session | `restartSession` |
| `ESC` | Exit the program | `Platform.exit` |

The handler is intentionally tiny. It translates keys into **intent-revealing
method calls**; the actual behavior lives in named methods. That makes the
controls easy to change without touching the event plumbing.

A `switch` expression would also work:

```java
switch (event.getCode()) {
    case SPACE -> togglePause();
    case R -> restartSession();
    case ESCAPE -> Platform.exit();
    default -> { }
}
```

The `if`/`else` chain is used here because it is simple and explicit.

---

## 10. Trials, sessions, and orchestration

### 10.1 Vocabulary

The program uses three related terms:

- **Walk**: one self-avoiding path from the center to a stopping point.
- **Trial**: one animated walk, including its setup and result.
- **Session**: all requested trials, plus the final statistics.

Keeping those words distinct avoids confusion in method names such as
`resetWalk`, `startNextTrial`, and `finishSession`.

### 10.2 The orchestration state machine

```text
resetSession()
    │
    ▼
startNextTrial() ──► resetWalk() ──► timeline.play()
    ▲                                      │
    │                                      ▼
    │                                 takeStep()
    │                                      │
    │                         ┌────────────┴────────────┐
    │                         │                         │
    │                   border reached            still moving
    │                         │                         │
    │                         ▼                         └──► next tick
    │                    finishWalk()
    │                         │
    │            ┌────────────┴────────────┐
    │            │                         │
    │      more trials                last trial
    │            │                         │
    │            ▼                         ▼
    └── intermission.playFromStart()   finishSession()
```

### 10.3 `resetSession`

```java
private void resetSession() {
    borderCount = 0;
    deadEndCount = 0;
    totalSteps = 0;
    minSteps = Integer.MAX_VALUE;
    maxSteps = 0;
    currentRun = 0;
    sessionDone = false;
    paused = false;
    finished = false;
    finishReason = "";

    pathLayer.getChildren().clear();
    trialLabel.setText("Trial 1 of " + totalRuns);
    progressLabel.setTextFill(Color.web("#64748b"));
    progressLabel.setText("Waiting to start...");
    statsLabel.setText("");
}
```

This resets **all** session-wide state in one place. A single reset method is
easier to keep correct than scattering resets across event handlers.

`minSteps` uses `Integer.MAX_VALUE` as a sentinel. The first real walk will
always be smaller, so the first call to `Math.min` establishes the minimum.
`finishSession` handles the theoretical case of zero completed trials so that
the sentinel never leaks into the output.

### 10.4 `startNextTrial`

```java
private void startNextTrial() {
    intermission.stop();
    currentRun++;

    if (currentRun > totalRuns) {
        finishSession();
        return;
    }

    resetWalk();
    trialLabel.setText("Trial " + currentRun + " of " + totalRuns);
    updateStatsLabel();
    ...
}
```

This method has one job: advance the session to the next trial. It stops any
pending intermission, increments the counter, checks the stopping condition,
resets the walk, and starts the new timeline.

Calling `intermission.stop()` at the beginning is defensive. It makes the
method safe whether it was called by the intermission's `onFinished` handler,
by `restartSession`, or directly at startup.

### 10.5 `finishWalk`

```java
private void finishWalk(boolean reachedBorder, String reason) {
    if (finished) {
        return;
    }
    finished = true;
    finishReason = reason;
    if (timeline != null) {
        timeline.stop();
    }

    if (reachedBorder) {
        borderCount++;
    } else {
        deadEndCount++;
    }
    totalSteps += steps;
    minSteps = Math.min(minSteps, steps);
    maxSteps = Math.max(maxSteps, steps);
    ...
}
```

This is the single place where a walk's result is recorded. Both termination
paths — border and dead end — funnel through here, so the statistics cannot
drift out of sync with the visual result.

The `if (finished) return;` guard makes the method idempotent: calling it
twice cannot double-count a trial.

### 10.6 `finishSession`

```java
private void finishSession() {
    sessionDone = true;
    paused = false;
    trialLabel.setText("All " + totalRuns + " trial" + (totalRuns == 1 ? "" : "s") + " complete");

    int completed = borderCount + deadEndCount;
    ...
}
```

Once `sessionDone` is `true`, `togglePause` refuses to do anything. `R` still
works because `restartSession` explicitly clears the flag through
`resetSession`.

### 10.7 `restartSession`

```java
private void restartSession() {
    if (timeline != null) {
        timeline.stop();
    }
    intermission.stop();
    resetSession();
    startNextTrial();
}
```

`R` repeats the **session**, not just the current walk: same grid size, same
run count, statistics cleared. That matches the hint text and makes the key
useful after the final summary is printed.

---

## 11. Statistics and the Wilson interval

### 11.1 What is being measured?

A trial is a **success** if the walk reaches the window border. It is a
**failure** if it gets trapped with no unvisited neighbors. The program reports:

```text
successes / completed trials
```

That is an empirical estimate of the probability that a random walk on this
grid reaches the border before trapping itself.

The wording matters: the walk is self-avoiding by construction, so "without
running into itself" means "before its own trail blocks every exit", not
"without ever touching itself".

### 11.2 The point estimate

```java
double rate = completed == 0 ? 0.0 : (double) borderCount / completed;
double percent = rate * 100.0;
```

The cast to `double` is required. `borderCount / completed` would perform
integer division and produce `0` or `1` for almost every realistic case.

### 11.3 Why a confidence interval?

A small batch of trials can be misleading. If 4 out of 5 walks reach the
border, the point estimate is 80%, but the true probability could plausibly be
much lower or higher. A confidence interval communicates that uncertainty.

The program uses the **Wilson score interval**, which behaves better than the
simple normal approximation when the proportion is near 0 or 1, and when the
sample size is small.

For `k` successes out of `n` trials and a chosen `z`:

```text
          p̂ + z²/(2n)  ±  z · sqrt( p̂(1 − p̂)/n + z²/(4n²) )
center = ─────────────────────────────────────────────────────
                          1 + z²/n
```

The code returns `center - margin` and `center + margin`, clamped to
`[0, 1]`:

```java
private static double[] wilsonInterval(int successes, int trials, double z) {
    if (trials == 0) {
        return new double[] { 0.0, 1.0 };
    }
    double p = (double) successes / trials;
    double denominator = 1.0 + z * z / trials;
    double center = (p + z * z / (2.0 * trials)) / denominator;
    double margin = z * Math.sqrt(p * (1.0 - p) / trials + z * z / (4.0 * trials * trials))
            / denominator;
    return new double[] {
            Math.max(0.0, center - margin),
            Math.min(1.0, center + margin)
    };
}
```

`Z_95 = 1.959963984540054` is the two-sided 95% critical value.

### 11.4 Worked example

Suppose 19 of 25 walks reach the border.

```text
p̂ = 19 / 25 = 0.76
n = 25
z = 1.96

Wilson interval ≈ [0.566, 0.885]
```

So the program reports:

```text
Estimated probability of reaching the border : 76.0%
95% confidence interval (Wilson)            : 56.6% to 88.5%
```

The point estimate is the best single guess from this sample; the interval is
the range that is plausible given the sample size. More trials generally
produce a narrower interval.

### 11.5 Length statistics

```java
totalSteps += steps;
minSteps = Math.min(minSteps, steps);
maxSteps = Math.max(maxSteps, steps);
...
double average = completed == 0 ? 0.0 : (double) totalSteps / completed;
```

`totalSteps` is a `long`. With up to 100 trials on a 100 × 100 grid, a walk
could visit thousands of intersections, so a 64-bit accumulator removes any
doubt about overflow. The per-walk `steps` remains an `int` because one walk
cannot exceed the number of intersections.

### 11.6 What the statistic does *not* prove

The estimate is based on random sampling from one algorithm on one grid size.
It is not a mathematical derivation of the true probability, and it will vary
from run to run. That is exactly why the confidence interval is printed
alongside the point estimate.

---

## 12. Terminal input and argument parsing

### 12.1 Reading a line safely

```java
private static final BufferedReader TERMINAL =
        new BufferedReader(new InputStreamReader(System.in));
```

A single shared `BufferedReader` is used for both prompts. Creating a new
reader for each prompt can lose buffered input when the user pipes multiple
lines at once, because the first reader may have consumed more than one line.

The read pattern handles three cases:

```java
try {
    line = TERMINAL.readLine();
} catch (IOException exception) {
    line = null;
}
```

- Normal input: a string.
- End of input / no terminal: `null`.
- I/O error: treated like no input.

Then:

```java
if (line == null) {
    return DEFAULT_GRID_SIZE;
}
line = line.trim();
if (line.isEmpty()) {
    return DEFAULT_GRID_SIZE;
}
```

Blank input means "accept the default". This is friendlier than forcing the
user to type a value.

### 12.2 Validation loop

Each prompt allows up to five attempts:

```java
for (int attempt = 1; attempt <= 5; attempt++) {
    ...
    Integer parsed = parseGridSize(line);
    if (parsed != null) {
        return parsed;
    }
    System.out.printf("  \"%s\" is not a whole number from %d to %d. Try again.%n",
            line, MIN_GRID_SIZE, MAX_GRID_SIZE);
}
```

If the user keeps entering invalid values, the program falls back to a default
instead of looping forever. That is a **fail-safe** design: bad input degrades
to a sensible result rather than crashing or hanging.

### 12.3 One parsing pipeline

```java
private static Integer parseGridSize(String value) {
    Integer parsed = parseInteger(value);
    if (parsed != null && parsed >= MIN_GRID_SIZE && parsed <= MAX_GRID_SIZE) {
        return parsed;
    }
    return null;
}

private static Integer parseRunCount(String value) {
    Integer parsed = parseInteger(value);
    if (parsed != null && parsed >= MIN_RUNS && parsed <= MAX_RUNS) {
        return parsed;
    }
    return null;
}

private static Integer parseInteger(String value) {
    try {
        return Integer.parseInt(value.trim());
    } catch (NumberFormatException ignored) {
        return null;
    }
}
```

Each method has one concern:

- `parseInteger` handles syntax.
- `parseGridSize` and `parseRunCount` handle range rules.
- Callers decide what to do with `null`.

Returning `null` for "invalid" is simple, but it does mean every caller must
check. An alternative would be an `OptionalInt` or a small result type. For a
program this size, the nullable `Integer` is clear enough.

### 12.4 The `Options` record

```java
private record Options(int gridSize, int runs) {
}
```

A `record` is a compact, immutable data carrier. The compiler generates the
constructor, accessors (`gridSize()`, `runs()`), `equals`, `hashCode`, and
`toString`.

Using `0` as the "absent" value works because valid grid sizes start at 2 and
valid run counts start at 1. The meaning is documented next to the record.

### 12.5 Command-line forms

`optionsFromArgs` accepts two styles:

```text
20 25
--size=20 --runs=25
```

It first scans for named options, then fills any gaps from positional
arguments. Invalid values produce a warning and are ignored rather than
aborting the program. That keeps the CLI forgiving while still validating
anything that is actually used.

### 12.6 Passing values to JavaFX

```java
launch(Integer.toString(size), Integer.toString(runs));
```

JavaFX turns those into strings in `getParameters().getRaw()`. They are
converted back to integers in `start`. The conversion is intentional: the
JavaFX launch API deals in strings, and the application's internal API deals in
validated integers.

---

## 13. Design principles in practice

This section maps general principles to concrete lines in the program.

### 13.1 Single responsibility

Each method does one thing:

| Method | Responsibility |
| --- | --- |
| `main` | Collect configuration and launch |
| `start` | Build the scene, wire events, show the stage |
| `buildGrid` | Create the static grid layer |
| `buildHud` | Create the labels and HUD container |
| `buildHint` | Create the control hint |
| `resetSession` | Clear session-wide state |
| `startNextTrial` | Advance to the next trial |
| `resetWalk` | Reset one walk and its visuals |
| `takeStep` | Perform one walk step |
| `addOption` | Validate one candidate move |
| `drawSegment` | Draw one line segment |
| `finishWalk` | Record and display one result |
| `finishSession` | Print aggregate statistics |
| `togglePause` | Pause or resume |
| `restartSession` | Repeat the session |
| `wilsonInterval` | Compute a confidence interval |

Small methods are easier to name, test, and change. If a method needs the word
"and" to describe it, it probably wants to be split.

### 13.2 Separation of concerns

The program keeps three kinds of state conceptually separate:

- **Model**: `visited`, `column`, `row`, `steps`, counters.
- **View**: panes, shapes, labels, colors.
- **Control**: key handlers, timelines, intermissions.

They still live in one class, but the code is grouped with section comments and
each method mostly touches one concern. `takeStep` is the seam where model and
view meet, and that is appropriate: a step changes both by definition.

### 13.3 Encapsulation

All state is `private`. Nothing outside the class can mutate `visited` or the
counters. The only public members are `main` and the overridden `start`, which
is exactly the surface JavaFX requires.

Helper methods are `private` unless they are static utilities used before an
instance exists. This keeps the API small.

### 13.4 Named constants

```java
private static final int GRID_PIXELS = 760;
private static final int STEP_DELAY_MS = 170;
private static final int FAST_STEP_DELAY_MS = 12;
private static final double Z_95 = 1.959963984540054;
```

Named constants document intent and make tuning safe. Changing the animation
speed is a one-line edit, not a search for a stray `170`.

The program still has some local visual constants (for example, the border
offset and shadow radii). Those are acceptable because they are used once and
are part of a single visual expression. The important rule is: **if a value
carries meaning or is reused, give it a name.**

### 13.5 Guard clauses

```java
if (finished || paused) {
    return;
}

if (options.isEmpty()) {
    finishWalk(false, "dead end - no unvisited paths remain");
    return;
}
```

Guard clauses make the "keep going" path the main path. They also make
termination conditions impossible to miss.

### 13.6 DRY (Don't Repeat Yourself)

- `parseInteger` is shared by both range validators.
- `vertexX` and `vertexY` centralize coordinate conversion.
- `pathWidth`, `markerRadius`, and `pathColor` centralize visual tuning.
- `updateStatsLabel` is called from both `startNextTrial` and `finishWalk`.
- `isWindowBorder` is used for both the pre-step and post-step checks.

Duplication is not always bad, but repeated **knowledge** is. If the border
test changed, it should change in one place.

### 13.7 Pure helpers

```java
private boolean isWindowBorder(int c, int r) { ... }
private double vertexX(int c) { ... }
private Color pathColor(int step) { ... }
private static double[] wilsonInterval(...) { ... }
```

These methods do not read or write mutable state (except `wilsonInterval`,
which is static). Pure helpers are easy to test and reason about. In a larger
project, they would be candidates for extraction into utility classes.

### 13.8 Fail-safe defaults

- Missing command-line values fall back to prompts.
- Blank input falls back to defaults.
- Invalid input retries, then falls back to defaults.
- No terminal (`readLine` returns `null`) falls back to defaults.
- `wilsonInterval(0, 0, z)` returns `[0, 1]` instead of dividing by zero.
- `finishWalk` is idempotent.
- `addOption` checks bounds before indexing.

The program is designed to survive ordinary mistakes without crashing.

### 13.9 Defensive state checks

```java
if (timeline != null) {
    timeline.stop();
}
```

`timeline` is `null` before the first trial starts. The null check makes
`finishWalk` and `restartSession` safe in every lifecycle phase. The pause
handler also checks `Animation.Status` before acting. These checks cost almost
nothing and prevent hard-to-reproduce edge-case crashes.

### 13.10 Meaningful names

The names describe domain concepts, not implementation details:

- `borderCount` / `deadEndCount`
- `totalRuns` / `currentRun`
- `resetWalk` / `startNextTrial` / `finishSession`
- `isWindowBorder`
- `wilsonInterval`

A reader can guess what a method does before reading its body. That is the
point of naming.

### 13.11 Comments explain *why*

Examples:

```java
// The default modena stylesheet paints the scene root, so give it the
// dark background explicitly instead of relying on the Scene fill.
```

```java
// A small marker that stays behind at the starting intersection.
```

```java
/** Wilson score interval, which behaves well for small sample sizes. */
```

These comments add information that the code cannot express by itself. They do
not narrate obvious statements like "increment steps".

### 13.12 Incremental UI updates

The program does not rebuild the scene every step. It adds one `Line`, moves
the existing `Circle`, and updates label text. Only `resetWalk` clears the path
layer.

This matters for performance: rebuilding thousands of nodes per frame would be
wasteful. JavaFX is designed for exactly this style of incremental mutation.

---

## 14. How the pieces interact

### 14.1 Startup

```text
main
 ├─ printBanner
 ├─ optionsFromArgs
 ├─ promptForGridSize / promptForRunCount
 └─ launch(size, runs)
      └─ start(stage)
           ├─ parse parameters
           ├─ buildGrid      → gridLayer
           ├─ buildHud       → hud + label fields
           ├─ buildHint      → hint
           ├─ new StackPane  → root
           ├─ new Scene      → scene + key handler
           ├─ stage.show()
           └─ startNextTrial
```

### 14.2 One animation tick

```text
Timeline fires
  └─ takeStep
       ├─ isWindowBorder? ──yes──► finishWalk
       ├─ addOption × 4
       ├─ options empty? ──yes──► finishWalk
       ├─ choose next
       ├─ update visited, column, row, steps
       ├─ drawSegment ──► pathLayer
       ├─ move head
       ├─ update progressLabel
       └─ isWindowBorder? ──yes──► finishWalk
```

### 14.3 One completed trial

```text
finishWalk
  ├─ stop timeline
  ├─ update borderCount / deadEndCount / step stats
  ├─ recolor head, add end ring
  ├─ update progressLabel
  ├─ print trial line
  └─ more trials?
       ├─ yes → intermission.playFromStart()
       └─ no  → finishSession
```

### 14.4 Key press

```text
Scene key handler
  ├─ SPACE  → togglePause
  │             ├─ pause/resume timeline
  │             └─ pause/resume intermission
  ├─ R      → restartSession
  │             ├─ stop timeline + intermission
  │             ├─ resetSession
  │             └─ startNextTrial
  └─ ESC    → Platform.exit
```

### 14.5 Who owns what

| State | Owner | Read by | Changed by |
| --- | --- | --- | --- |
| `gridSize`, `cellSize` | `AI_JavaFX` | grid, walk, stats | `start` |
| `visited`, `column`, `row`, `steps` | `AI_JavaFX` | walk logic | `resetWalk`, `takeStep` |
| `borderCount`, `deadEndCount`, counts | `AI_JavaFX` | summary, HUD | `resetSession`, `finishWalk` |
| `timeline`, `intermission` | `AI_JavaFX` | pause/restart | `startNextTrial`, `finishWalk` |
| `pathLayer`, `head`, labels | `AI_JavaFX` | view updates | `build*`, `reset*`, `finish*` |

---

## 15. Ideas for extending the program

These are natural next steps if you want to practice.

### 15.1 Add a speed control

Add `+` and `-` keys that adjust `STEP_DELAY_MS` and recreate the timeline.
You already have the pattern in `startNextTrial`.

### 15.2 Add a pause indicator to the HUD

Instead of only changing the progress label, add a dedicated `Label` that shows
`RUNNING`, `PAUSED`, or `DONE`. This is a good exercise in adding a field and
updating it from one place.

### 15.3 Export results

Write one CSV row per trial:

```text
trial,outcome,steps
1,border,84
2,deadend,31
```

Use `java.nio.file.Files` and a `StringBuilder`. Keep file I/O off the JavaFX
Application Thread, or do it after all trials finish.

### 15.4 Replace `int[]` with a record

```java
private record Point(int column, int row) { }
```

Then `List<Point>` makes the code read better:

```java
Point next = options.get(random.nextInt(options.size()));
column = next.column();
row = next.row();
```

This is a tradeoff: slightly more allocation, much better readability.

### 15.5 Use an enum for directions

```java
private enum Direction {
    RIGHT(1, 0), LEFT(-1, 0), DOWN(0, 1), UP(0, -1);

    final int dColumn;
    final int dRow;

    Direction(int dColumn, int dRow) {
        this.dColumn = dColumn;
        this.dRow = dRow;
    }
}
```

Then iterate over `Direction.values()` instead of writing four `addOption`
calls. This scales better if you later add diagonal moves.

### 15.6 Extract a `Walk` class

A `Walk` could own `visited`, `column`, `row`, `steps`, and expose:

```java
boolean isFinished();
void step(Random random);
int steps();
boolean reachedBorder();
```

The JavaFX class would then only handle drawing and orchestration. This is the
classic **model/view separation** refactor and a good next step in learning
object-oriented design.

### 15.7 Extract a `TrialRunner`

A `TrialRunner` could own the trial loop, timing, and statistics. The
`Application` subclass would build the UI and delegate. This would make the
statistics logic unit-testable without launching JavaFX.

### 15.8 Use `Canvas` for very large grids

The scene graph is convenient and fast enough here. For tens of thousands of
segments, a `Canvas` with a `GraphicsContext` can be more efficient because it
avoids creating a node per segment. The tradeoff is that you lose the scene
graph's built-in hit testing and styling.

### 15.9 Bind labels to properties

Instead of manually calling `progressLabel.setText(...)`, you could keep a
`StringProperty` in the model and bind the label:

```java
progressLabel.textProperty().bind(model.progressProperty());
```

This is the JavaFX **observable property** pattern. It reduces manual update
calls but adds indirection. For a program this small, direct updates are
simpler; for a larger app, binding is often cleaner.

### 15.10 Add FXML and a controller

The HUD could be described in FXML and loaded with `FXMLLoader`. The controller
would hold the event handlers. This separates layout from logic and is common
in larger JavaFX applications. It is overkill for the current size, but a good
exercise once the concepts are familiar.

---

## 16. Honest tradeoffs and possible refactors

Good code is not code with no tradeoffs; it is code whose tradeoffs are
understood.

### 16.1 One class is appropriate here, but it has limits

`AI_JavaFX` is about 790 lines including comments. That is small enough to keep
in one file, and keeping it together makes the program easy to read from top to
bottom. At a few thousand lines, the lack of separate model/view/controller
classes would become a real problem.

### 16.2 The prompt methods are similar

`promptForGridSize` and `promptForRunCount` share the same structure. They
could be generalized:

```java
private static int promptForInt(String label, int min, int max, int defaultValue)
```

The duplication is currently acceptable because the two prompts differ in
wording and range, and keeping them separate is easy to read. If a third prompt
were added, extracting a helper would be the right move.

### 16.3 Visual constants are inline

Values such as `0.85`, `1.7`, `1.9`, `14`, and `18` are local visual tuning.
They are not reused, so they do not need names. If the design grew, a
`Theme` class or CSS stylesheet would be a better home for them.

### 16.4 `int[]` for points is terse

It is fast and avoids a class, but it is less readable than a `record Point`.
The current choice is reasonable for a small algorithm; the record is a clear
improvement if readability matters more than allocation.

### 16.5 The statistics are empirical

The program reports an estimate from the trials you requested. It does not
prove the mathematical probability of success. The confidence interval makes
the uncertainty explicit, which is the right way to present a sample-based
result.

### 16.6 Large batches can take a while

Even at 12 ms per step, 100 trials on a 100 × 100 grid can take minutes because
some walks are long. Options include a faster delay, a "skip animation after
the first trial" mode, or running the statistics headlessly and only animating
a sample. Each is a reasonable extension depending on the goal.

### 16.7 A tiny redundancy

`finishSession` stores `completed = borderCount + deadEndCount` even though it
should equal `totalRuns`. Using the actual completed count is defensive: if a
future change ever starts a trial without finishing it, the percentages still
describe the trials that actually completed.

---

## 17. Glossary

| Term | Meaning |
| --- | --- |
| **Scene graph** | The tree of nodes that JavaFX renders. |
| **Node** | Any visual element in the scene graph. |
| **Parent** | A node that contains other nodes (e.g. `Pane`, `VBox`). |
| **Leaf** | A node with no children (e.g. `Label`, `Circle`, `Line`). |
| **Stage** | The top-level window. |
| **Scene** | The container for the scene graph and input handlers. |
| **Layout pane** | A parent that positions/resizes its children (`StackPane`, `VBox`). |
| **Region** | Base class for resizable UI controls and containers. |
| **Timeline** | An animation that fires key frames over time. |
| **KeyFrame** | A scheduled point in a `Timeline`. |
| **PauseTransition** | A one-shot delay animation. |
| **FX Application Thread** | The single thread that runs UI code and animations. |
| **Self-avoiding walk** | A path that never visits the same vertex twice. |
| **Trial** | One complete walk in this program. |
| **Session** | All requested trials plus the summary. |
| **Wilson interval** | A confidence interval for a proportion that works well for small samples. |

---

## 18. Suggested reading order

If you want to study the source in a logical order rather than top to bottom:

1. **`main` and `start`** — understand how the program gets from the terminal
   to a visible window.
2. **`buildGrid`, `buildHud`, `buildHint`** — learn the scene graph by seeing
   which nodes are created and where they are placed.
3. **`resetWalk` and `takeStep`** — the heart of the algorithm.
4. **`startNextTrial`, `finishWalk`, `finishSession`** — the trial lifecycle.
5. **`togglePause`, `restartSession`** — how input changes the state machine.
6. **`wilsonInterval` and the `parse*` methods** — smaller, self-contained
   utilities.
7. **`optionsFromArgs` and the prompt methods** — how configuration reaches the
   application.

As you read, ask three questions for each method:

- What state does it read?
- What state does it change?
- What would break if it were called twice, or at the wrong time?

Those questions are the fastest way to understand a stateful GUI program.

---

## Quick reference: build and run

```bash
cd ~/Projects/CSC-190/AI_JavaFX
mvn clean javafx:run
```

Command-line values:

```bash
mvn javafx:run -Djavafx.args="20 25"
mvn javafx:run -Djavafx.args="--size=20 --runs=25"
```

Controls:

| Key | Action |
| --- | --- |
| `SPACE` | Pause / resume |
| `R` | Repeat the session |
| `ESC` | Quit |
