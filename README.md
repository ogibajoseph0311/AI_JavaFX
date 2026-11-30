# AI_JavaFX

An animated **self-avoiding random walk** built with JavaFX and Maven.

The walk starts at the center of a grid, travels along the borders of the
cells, and never visits the same intersection twice. It stops when it reaches
the border of the window or when no unvisited path remains.

## Requirements

- JDK 27 (the project uses JavaFX 27)
- Maven 3.10 or newer

## Run

```bash
cd ~/Projects/CSC-190/AI_JavaFX
mvn clean javafx:run
```

The program asks for the grid size in the terminal before the window opens:

```text
Enter grid size (cells per side, 2-100) [10]:
```

Enter the number of cells on each side, then the grid is built to that size
and the animation begins. If no terminal is attached (for example, when
launched from an IDE), the default size of 10 is used.

The window is intentionally not resizable: the outer grid line *is* the
window border where the walk ends.

### Pass the size on the command line

```bash
mvn javafx:run -Djavafx.args="20"
```

`--size=20` is accepted as well.

## Controls

| Key | Action |
| --- | --- |
| `SPACE` | Pause / resume the walk |
| `R` | Start a new random walk on the same grid |
| `ESC` | Quit |

## How it works

- A grid of `n x n` cells has `(n + 1) x (n + 1)` intersections.
- The walk starts at the center intersection and marks it visited.
- At every step it looks at the four neighboring intersections. Visited
  intersections are removed from the choices, and one of the remaining
  neighbors is chosen at random.
- The segment is drawn immediately, so the path unfolds step by step.
- Reaching an intersection on the outer edge of the grid ends the walk,
  because that is the border of the window.
- If all neighbors are already visited, the walk is trapped and ends there.

A `Timeline` advances the walk every 170 ms after a short start delay. The
trail shifts from cyan to violet as it grows, and the head marker turns amber
with a ring when the walk finishes.

## Project layout

```text
AI_JavaFX/
├── pom.xml
├── README.md
└── src/main/java/csc190/aijavafx/AI_JavaFX.java
```
