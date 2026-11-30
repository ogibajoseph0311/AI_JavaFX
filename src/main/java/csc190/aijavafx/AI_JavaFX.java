package csc190.aijavafx;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.effect.DropShadow;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.Background;
import javafx.scene.layout.BackgroundFill;
import javafx.scene.layout.Border;
import javafx.scene.layout.BorderStroke;
import javafx.scene.layout.BorderStrokeStyle;
import javafx.scene.layout.BorderWidths;
import javafx.scene.layout.CornerRadii;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Line;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.stage.Stage;
import javafx.util.Duration;

/**
 * AI_JavaFX
 *
 * <p>An animated self-avoiding random walk. The grid is specified in the
 * terminal before the window opens. The walk starts at the center intersection
 * of the grid, moves along the borders of the cells, never visits the same
 * intersection twice, and stops when it reaches the border of the window or
 * when it has no unvisited neighbor left to move to.</p>
 */
public class AI_JavaFX extends Application {

    /** The grid is always drawn as a square in this many pixels. */
    private static final int GRID_PIXELS = 760;

    private static final int MIN_GRID_SIZE = 2;
    private static final int MAX_GRID_SIZE = 100;
    private static final int DEFAULT_GRID_SIZE = 10;

    /** Delay between two steps of the walk, in milliseconds. */
    private static final int STEP_DELAY_MS = 170;

    /** Short pause after the window opens, before the first step. */
    private static final int START_DELAY_MS = 450;

    private final Random random = new Random();

    /** Number of cells on each side of the grid. */
    private int gridSize;

    /** Pixels per cell. */
    private double cellSize;

    /** visited[column][row] is true once the walk has used that intersection. */
    private boolean[][] visited;

    private int column;
    private int row;
    private int steps;
    private boolean finished;
    private boolean paused;

    private Pane pathLayer;
    private Circle head;
    private Label progressLabel;

    private Timeline timeline;

    public static void main(String[] args) {
        printBanner();

        int size = gridSizeFromArgs(args);
        if (size > 0) {
            System.out.println("Using grid size " + size + " from the command line.");
        } else {
            size = promptForGridSize();
        }

        System.out.println("Building a " + size + " x " + size + " grid and starting the walk...");
        launch(Integer.toString(size));
    }

    @Override
    public void start(Stage stage) {
        gridSize = Integer.parseInt(getParameters().getRaw().get(0));
        cellSize = (double) GRID_PIXELS / gridSize;

        Pane canvas = new Pane();
        canvas.setMinSize(GRID_PIXELS, GRID_PIXELS);
        canvas.setPrefSize(GRID_PIXELS, GRID_PIXELS);
        canvas.setMaxSize(GRID_PIXELS, GRID_PIXELS);

        Pane gridLayer = buildGrid();
        pathLayer = new Pane();
        pathLayer.setMouseTransparent(true);
        canvas.getChildren().addAll(gridLayer, pathLayer);

        VBox hud = buildHud();
        Label hint = buildHint();

        StackPane root = new StackPane(canvas, hud, hint);
        // The default modena stylesheet paints the scene root, so give it the
        // dark background explicitly instead of relying on the Scene fill.
        root.setBackground(new Background(new BackgroundFill(
                Color.web("#0b1220"), CornerRadii.EMPTY, Insets.EMPTY)));
        StackPane.setAlignment(hud, Pos.TOP_LEFT);
        StackPane.setMargin(hud, new Insets(14));
        StackPane.setAlignment(hint, Pos.BOTTOM_RIGHT);
        StackPane.setMargin(hint, new Insets(14));

        resetWalk();

        Scene scene = new Scene(root, GRID_PIXELS, GRID_PIXELS, Color.web("#0b1220"));
        scene.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.SPACE) {
                togglePause();
            } else if (event.getCode() == KeyCode.R) {
                restartWalk();
            } else if (event.getCode() == KeyCode.ESCAPE) {
                Platform.exit();
            }
        });

        stage.setTitle("AI_JavaFX - Self-Avoiding Random Walk (" + gridSize + " x " + gridSize + " grid)");
        stage.setResizable(false);
        stage.setScene(scene);

        timeline = new Timeline(new KeyFrame(Duration.millis(STEP_DELAY_MS), event -> takeStep()));
        timeline.setCycleCount(Animation.INDEFINITE);
        timeline.setDelay(Duration.millis(START_DELAY_MS));

        stage.show();
        timeline.play();
    }

    // ------------------------------------------------------------------
    // Grid and interface construction
    // ------------------------------------------------------------------

    private Pane buildGrid() {
        Pane layer = new Pane();
        layer.setMouseTransparent(true);

        Color lineColor = Color.web("#1e293b");
        double lineWidth = Math.max(0.35, Math.min(1.0, cellSize * 0.02));

        // Interior cell borders.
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

        // The window border: the walk stops when it reaches one of these edges.
        Rectangle border = new Rectangle(0.75, 0.75, GRID_PIXELS - 1.5, GRID_PIXELS - 1.5);
        border.setFill(Color.TRANSPARENT);
        border.setStroke(Color.web("#475569"));
        border.setStrokeWidth(1.5);
        layer.getChildren().add(border);

        return layer;
    }

    private VBox buildHud() {
        Label title = new Label("AI_JavaFX");
        title.setFont(Font.font("System", FontWeight.BOLD, 16));
        title.setTextFill(Color.web("#f8fafc"));

        Label gridLabel = new Label(gridSize + " x " + gridSize + " cells  ·  "
                + (gridSize + 1) + " x " + (gridSize + 1) + " intersections");
        gridLabel.setFont(Font.font("System", 12));
        gridLabel.setTextFill(Color.web("#94a3b8"));

        progressLabel = new Label(progressText());
        progressLabel.setFont(Font.font("System", 12));
        progressLabel.setTextFill(Color.web("#64748b"));

        VBox hud = new VBox(2, title, gridLabel, progressLabel);
        hud.setPadding(new Insets(10, 14, 10, 14));
        hud.setBackground(new Background(new BackgroundFill(
                Color.web("#0f172a", 0.88), new CornerRadii(10), Insets.EMPTY)));
        hud.setBorder(new Border(new BorderStroke(
                Color.web("#334155"), BorderStrokeStyle.SOLID, new CornerRadii(10), new BorderWidths(1))));
        hud.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        hud.setMouseTransparent(true);
        return hud;
    }

    private Label buildHint() {
        Label hint = new Label("SPACE pause    R restart    ESC quit");
        hint.setFont(Font.font("System", 11));
        hint.setTextFill(Color.web("#64748b"));
        hint.setPadding(new Insets(6, 10, 6, 10));
        hint.setBackground(new Background(new BackgroundFill(
                Color.web("#0f172a", 0.72), new CornerRadii(8), Insets.EMPTY)));
        hint.setMouseTransparent(true);
        return hint;
    }

    // ------------------------------------------------------------------
    // Walk logic
    // ------------------------------------------------------------------

    /** Puts the walk back at the center and clears everything drawn on the path layer. */
    private void resetWalk() {
        visited = new boolean[gridSize + 1][gridSize + 1];
        column = gridSize / 2;
        row = gridSize / 2;
        steps = 0;
        finished = false;
        paused = false;
        visited[column][row] = true;

        pathLayer.getChildren().clear();

        // A small marker that stays behind at the starting intersection.
        Circle startDot = new Circle(vertexX(column), vertexY(row), markerRadius() * 0.5);
        startDot.setFill(Color.web("#64748b"));

        head = new Circle(vertexX(column), vertexY(row), markerRadius());
        head.setFill(Color.WHITE);
        head.setStroke(pathColor(0));
        head.setStrokeWidth(2);
        head.setEffect(new DropShadow(14, Color.web("#22d3ee")));

        pathLayer.getChildren().addAll(startDot, head);

        progressLabel.setTextFill(Color.web("#64748b"));
        progressLabel.setText(progressText());
    }

    /** Called once by the timeline for every frame of the animation. */
    private void takeStep() {
        if (finished || paused) {
            return;
        }

        if (isWindowBorder(column, row)) {
            finishWalk("reached the window border");
            return;
        }

        List<int[]> options = new ArrayList<>(4);
        addOption(options, column + 1, row);
        addOption(options, column - 1, row);
        addOption(options, column, row + 1);
        addOption(options, column, row - 1);

        if (options.isEmpty()) {
            finishWalk("dead end - no unvisited paths remain");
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
            finishWalk("reached the window border");
        } else {
            progressLabel.setText(progressText());
        }
    }

    /** Adds an intersection to the list of legal next moves, if it is unvisited. */
    private void addOption(List<int[]> options, int nextColumn, int nextRow) {
        if (nextColumn < 0 || nextColumn > gridSize || nextRow < 0 || nextRow > gridSize) {
            return;
        }
        if (!visited[nextColumn][nextRow]) {
            options.add(new int[] { nextColumn, nextRow });
        }
    }

    private void drawSegment(int fromColumn, int fromRow, int toColumn, int toRow) {
        Line segment = new Line(
                vertexX(fromColumn), vertexY(fromRow),
                vertexX(toColumn), vertexY(toRow));
        segment.setStroke(pathColor(steps));
        segment.setStrokeWidth(pathWidth());
        segment.setStrokeLineCap(StrokeLineCap.ROUND);
        pathLayer.getChildren().add(segment);
    }

    private void finishWalk(String reason) {
        if (finished) {
            return;
        }
        finished = true;
        timeline.stop();

        head.setFill(Color.web("#fbbf24"));
        head.setStroke(Color.web("#fbbf24"));
        head.setEffect(new DropShadow(18, Color.web("#fbbf24")));

        Circle endRing = new Circle(vertexX(column), vertexY(row), markerRadius() * 1.9);
        endRing.setFill(Color.TRANSPARENT);
        endRing.setStroke(Color.web("#fbbf24"));
        endRing.setStrokeWidth(2);
        endRing.setOpacity(0.9);
        pathLayer.getChildren().add(endRing);
        head.toFront();

        progressLabel.setTextFill(Color.web("#fbbf24"));
        progressLabel.setText("Finished at step " + steps + "  ·  " + reason);

        System.out.printf("%nWalk finished after %d step%s: %s.%n",
                steps, steps == 1 ? "" : "s", reason);
        System.out.println("In the window: R = new walk, ESC = quit.");
    }

    private void togglePause() {
        if (finished) {
            return;
        }
        paused = !paused;
        if (paused) {
            timeline.pause();
            progressLabel.setText("Paused at step " + steps + "  ·  press SPACE to continue");
        } else {
            timeline.play();
            progressLabel.setText(progressText());
        }
    }

    private void restartWalk() {
        timeline.stop();
        resetWalk();
        System.out.println("Starting a new walk on the " + gridSize + " x " + gridSize + " grid...");
        timeline.playFromStart();
    }

    // ------------------------------------------------------------------
    // Small helpers
    // ------------------------------------------------------------------

    private boolean isWindowBorder(int c, int r) {
        return c == 0 || r == 0 || c == gridSize || r == gridSize;
    }

    private double vertexX(int c) {
        return c * cellSize;
    }

    private double vertexY(int r) {
        return r * cellSize;
    }

    private double pathWidth() {
        return Math.max(2.0, Math.min(5.0, cellSize * 0.10));
    }

    private double markerRadius() {
        return Math.max(3.0, Math.min(8.0, cellSize * 0.10));
    }

    /**
     * The trail shifts from cyan to violet as the walk gets longer, which makes
     * the direction of travel easy to read.
     */
    private Color pathColor(int step) {
        double span = Math.max(24.0, gridSize * 2.5);
        double amount = Math.min(1.0, step / span);
        return Color.hsb(192 + 85 * amount, 0.80, 1.0);
    }

    private String progressText() {
        int vertices = steps + 1;
        return "Step " + steps + "  ·  " + vertices
                + (vertices == 1 ? " vertex" : " vertices") + " visited";
    }

    // ------------------------------------------------------------------
    // Terminal input
    // ------------------------------------------------------------------

    private static void printBanner() {
        System.out.println();
        System.out.println("  +-----------------------------------------+");
        System.out.println("  |  AI_JavaFX - Self-Avoiding Random Walk  |");
        System.out.println("  +-----------------------------------------+");
        System.out.println("  The walk follows the cell borders and stops at the");
        System.out.println("  window border, or when it runs out of unvisited paths.");
        System.out.println();
    }

    /** Returns a valid size passed on the command line, or 0 when there is none. */
    private static int gridSizeFromArgs(String[] args) {
        for (String arg : args) {
            String value = arg.startsWith("--size=") ? arg.substring("--size=".length()) : arg;
            if (value.startsWith("-")) {
                continue;
            }
            Integer parsed = parseGridSize(value);
            if (parsed != null) {
                return parsed;
            }
            System.out.println("Ignoring invalid grid size \"" + arg + "\".");
        }
        return 0;
    }

    private static int promptForGridSize() {
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));

        for (int attempt = 1; attempt <= 5; attempt++) {
            System.out.printf("Enter grid size (cells per side, %d-%d) [%d]: ",
                    MIN_GRID_SIZE, MAX_GRID_SIZE, DEFAULT_GRID_SIZE);
            System.out.flush();

            String line;
            try {
                line = reader.readLine();
            } catch (IOException exception) {
                line = null;
            }

            if (line == null) {
                System.out.printf("%nNo terminal input received; using %d.%n", DEFAULT_GRID_SIZE);
                return DEFAULT_GRID_SIZE;
            }

            line = line.trim();
            if (line.isEmpty()) {
                return DEFAULT_GRID_SIZE;
            }

            Integer parsed = parseGridSize(line);
            if (parsed != null) {
                return parsed;
            }

            System.out.printf("  \"%s\" is not a whole number from %d to %d. Try again.%n",
                    line, MIN_GRID_SIZE, MAX_GRID_SIZE);
        }

        System.out.printf("Using the default size of %d.%n", DEFAULT_GRID_SIZE);
        return DEFAULT_GRID_SIZE;
    }

    private static Integer parseGridSize(String value) {
        try {
            int size = Integer.parseInt(value.trim());
            if (size >= MIN_GRID_SIZE && size <= MAX_GRID_SIZE) {
                return size;
            }
        } catch (NumberFormatException ignored) {
            // Fall through and return null.
        }
        return null;
    }
}
