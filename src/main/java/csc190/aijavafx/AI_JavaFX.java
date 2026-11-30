package csc190.aijavafx;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.PauseTransition;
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
 * <p>An animated self-avoiding random walk. The grid size and the number of
 * consecutive trials are specified in the terminal before the window opens.
 * Each walk starts at the center intersection of the grid, moves along the
 * borders of the cells, never visits the same intersection twice, and stops
 * when it reaches the border of the window or when it has no unvisited
 * neighbor left to move to.</p>
 *
 * <p>After the requested trials finish, the program prints the fraction of
 * walks that reached the border (a success) along with a 95% confidence
 * interval, which estimates the probability that a walk on this grid reaches
 * the border before it traps itself.</p>
 */
public class AI_JavaFX extends Application {

    /** The grid is always drawn as a square in this many pixels. */
    private static final int GRID_PIXELS = 760;

    private static final int MIN_GRID_SIZE = 2;
    private static final int MAX_GRID_SIZE = 100;
    private static final int DEFAULT_GRID_SIZE = 10;

    private static final int MIN_RUNS = 1;
    private static final int MAX_RUNS = 100;
    private static final int DEFAULT_RUNS = 1;

    /** Delay between two steps of the first run, in milliseconds. */
    private static final int STEP_DELAY_MS = 170;

    /** Delay between steps for runs after the first, so trial batches stay quick. */
    private static final int FAST_STEP_DELAY_MS = 12;

    /** Short pause after the window opens, before the first run. */
    private static final int START_DELAY_MS = 450;

    /** Pause between consecutive runs. */
    private static final int BETWEEN_RUNS_MS = 180;

    /** z-score for a 95% confidence interval. */
    private static final double Z_95 = 1.959963984540054;

    /** Shared terminal reader so consecutive prompts do not lose buffered lines. */
    private static final BufferedReader TERMINAL =
            new BufferedReader(new InputStreamReader(System.in));

    private final Random random = new Random();

    /** Number of cells on each side of the grid. */
    private int gridSize;

    /** Pixels per cell. */
    private double cellSize;

    /** Total number of runs requested for this session, and the current run number. */
    private int totalRuns;
    private int currentRun;

    /** Statistics collected across all runs. */
    private int borderCount;
    private int deadEndCount;
    private long totalSteps;
    private int minSteps = Integer.MAX_VALUE;
    private int maxSteps;

    /** visited[column][row] is true once the walk has used that intersection. */
    private boolean[][] visited;

    private int column;
    private int row;
    private int steps;
    private boolean finished;
    private boolean paused;
    private boolean sessionDone;
    private String finishReason = "";

    private Pane pathLayer;
    private Circle head;
    private Label progressLabel;
    private Label trialLabel;
    private Label statsLabel;

    private Timeline timeline;
    private PauseTransition intermission;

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

    @Override
    public void start(Stage stage) {
        List<String> parameters = getParameters().getRaw();
        Integer parsedSize = parameters.isEmpty() ? null : parseGridSize(parameters.get(0));
        gridSize = parsedSize != null ? parsedSize : DEFAULT_GRID_SIZE;
        Integer parsedRuns = parameters.size() > 1 ? parseRunCount(parameters.get(1)) : null;
        totalRuns = parsedRuns != null ? parsedRuns : DEFAULT_RUNS;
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

        intermission = new PauseTransition(Duration.millis(BETWEEN_RUNS_MS));
        intermission.setOnFinished(event -> startNextTrial());

        resetSession();

        Scene scene = new Scene(root, GRID_PIXELS, GRID_PIXELS, Color.web("#0b1220"));
        scene.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.SPACE) {
                togglePause();
            } else if (event.getCode() == KeyCode.R) {
                restartSession();
            } else if (event.getCode() == KeyCode.ESCAPE) {
                Platform.exit();
            }
        });

        stage.setTitle("AI_JavaFX - Self-Avoiding Random Walk (" + gridSize + " x "
                + gridSize + " grid, " + totalRuns + " run" + (totalRuns == 1 ? "" : "s") + ")");
        stage.setResizable(false);
        stage.setScene(scene);
        stage.show();

        startNextTrial();
    }

    // ------------------------------------------------------------------
    // Grid and interface construction
    // ------------------------------------------------------------------

    private Pane buildGrid() {
        Pane layer = new Pane();
        layer.setMouseTransparent(true);

        // Bright enough to read clearly against the dark background.
        Color lineColor = Color.web("#4b5f80");
        double lineWidth = Math.max(0.75, Math.min(1.4, cellSize * 0.025));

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
        Rectangle border = new Rectangle(0.85, 0.85, GRID_PIXELS - 1.7, GRID_PIXELS - 1.7);
        border.setFill(Color.TRANSPARENT);
        border.setStroke(Color.web("#8aa0bd"));
        border.setStrokeWidth(1.75);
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

        trialLabel = new Label("Trial 1 of " + totalRuns);
        trialLabel.setFont(Font.font("System", FontWeight.BOLD, 12));
        trialLabel.setTextFill(Color.web("#cbd5e1"));

        progressLabel = new Label(progressText());
        progressLabel.setFont(Font.font("System", 12));
        progressLabel.setTextFill(Color.web("#64748b"));

        statsLabel = new Label();
        statsLabel.setFont(Font.font("System", 12));
        statsLabel.setTextFill(Color.web("#38bdf8"));

        VBox hud = new VBox(2, title, gridLabel, trialLabel, progressLabel, statsLabel);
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
        Label hint = new Label("SPACE pause    R repeat session    ESC quit");
        hint.setFont(Font.font("System", 11));
        hint.setTextFill(Color.web("#64748b"));
        hint.setPadding(new Insets(6, 10, 6, 10));
        hint.setBackground(new Background(new BackgroundFill(
                Color.web("#0f172a", 0.72), new CornerRadii(8), Insets.EMPTY)));
        hint.setMouseTransparent(true);
        return hint;
    }

    // ------------------------------------------------------------------
    // Session and walk logic
    // ------------------------------------------------------------------

    /** Clears all trial statistics and prepares the interface for a fresh session. */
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

    /** Advances to the next trial, or prints the final summary when all are done. */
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

        int stepDelay = currentRun == 1 ? STEP_DELAY_MS : FAST_STEP_DELAY_MS;
        int startDelay = currentRun == 1 ? START_DELAY_MS : 120;

        timeline = new Timeline(new KeyFrame(Duration.millis(stepDelay), event -> takeStep()));
        timeline.setCycleCount(Animation.INDEFINITE);
        timeline.setDelay(Duration.millis(startDelay));
        timeline.play();
    }

    /** Puts the walk back at the center and clears everything drawn on the path layer. */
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
        updateStatsLabel();

        System.out.printf("[Trial %d/%d] Walk finished after %d step%s: %s.%n",
                currentRun, totalRuns, steps, steps == 1 ? "" : "s", reason);

        if (currentRun < totalRuns) {
            intermission.playFromStart();
        } else {
            finishSession();
        }
    }

    /** Prints the aggregated results once every requested trial has finished. */
    private void finishSession() {
        sessionDone = true;
        paused = false;
        trialLabel.setText("All " + totalRuns + " trial" + (totalRuns == 1 ? "" : "s") + " complete");

        int completed = borderCount + deadEndCount;
        double rate = completed == 0 ? 0.0 : (double) borderCount / completed;
        double percent = rate * 100.0;
        double average = completed == 0 ? 0.0 : (double) totalSteps / completed;
        int shortest = completed == 0 ? 0 : minSteps;
        double[] interval = wilsonInterval(borderCount, completed, Z_95);

        String line = "=".repeat(66);
        System.out.println();
        System.out.println(line);
        System.out.printf("  TRIAL SUMMARY - %d x %d grid, %d run%s%n",
                gridSize, gridSize, totalRuns, totalRuns == 1 ? "" : "s");
        System.out.println(line);
        System.out.printf("  Reached the window border : %d (%.1f%%)%n",
                borderCount, completed == 0 ? 0.0 : 100.0 * borderCount / completed);
        System.out.printf("  Trapped by its own trail  : %d (%.1f%%)%n",
                deadEndCount, completed == 0 ? 0.0 : 100.0 * deadEndCount / completed);
        System.out.println();
        System.out.printf("  Estimated probability of reaching the border : %.1f%%%n", percent);
        System.out.printf("  95%% confidence interval (Wilson)            : %.1f%% to %.1f%%%n",
                interval[0] * 100.0, interval[1] * 100.0);
        System.out.printf("  Average walk length                          : %.1f steps%n", average);
        System.out.printf("  Shortest / longest walk                      : %d / %d steps%n",
                shortest, maxSteps);
        System.out.println(line);
        System.out.println("  Press R in the window to repeat this session, or ESC to quit.");
        System.out.println();

        double statsPercent = percent;
        statsLabel.setText(String.format("Border reached in %d of %d runs (%.1f%%)",
                borderCount, completed, statsPercent));
    }

    private void togglePause() {
        if (sessionDone) {
            return;
        }

        paused = !paused;
        if (paused) {
            if (timeline != null && timeline.getStatus() == Animation.Status.RUNNING) {
                timeline.pause();
            }
            if (intermission.getStatus() == Animation.Status.RUNNING) {
                intermission.pause();
            }
            progressLabel.setTextFill(Color.web("#cbd5e1"));
            progressLabel.setText("Paused  ·  press SPACE to continue");
        } else {
            if (timeline != null && timeline.getStatus() == Animation.Status.PAUSED) {
                timeline.play();
            }
            if (intermission.getStatus() == Animation.Status.PAUSED) {
                intermission.play();
            }
            if (finished) {
                progressLabel.setTextFill(Color.web("#fbbf24"));
                progressLabel.setText("Finished at step " + steps + "  ·  " + finishReason);
            } else {
                progressLabel.setTextFill(Color.web("#64748b"));
                progressLabel.setText(progressText());
            }
        }
    }

    /** Repeats the whole session (same grid size and run count) from trial one. */
    private void restartSession() {
        if (timeline != null) {
            timeline.stop();
        }
        intermission.stop();
        resetSession();
        System.out.printf("%nRestarting the session: %d run%s on the %d x %d grid.%n",
                totalRuns, totalRuns == 1 ? "" : "s", gridSize, gridSize);
        startNextTrial();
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

    private void updateStatsLabel() {
        int completed = borderCount + deadEndCount;
        if (completed == 0) {
            statsLabel.setText("Borders reached: 0 of 0");
        } else {
            statsLabel.setText(String.format("Borders reached: %d of %d (%.1f%%)",
                    borderCount, completed, 100.0 * borderCount / completed));
        }
    }

    /** Wilson score interval, which behaves well for small sample sizes. */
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

    // ------------------------------------------------------------------
    // Terminal input
    // ------------------------------------------------------------------

    private static void printBanner() {
        System.out.println();
        System.out.println("  +------------------------------------------------+");
        System.out.println("  |  AI_JavaFX - Self-Avoiding Random Walk Trials  |");
        System.out.println("  +------------------------------------------------+");
        System.out.println("  Each walk follows the cell borders and stops at the");
        System.out.println("  window border, or when it runs out of unvisited paths.");
        System.out.println("  Consecutive trials estimate the chance of reaching");
        System.out.println("  the border before the walk traps itself.");
        System.out.println();
    }

    /** A validated size and run count passed on the command line (0 means absent). */
    private record Options(int gridSize, int runs) {
    }

    private static Options optionsFromArgs(String[] args) {
        int size = 0;
        int runs = 0;
        List<String> positional = new ArrayList<>();

        for (String arg : args) {
            if (arg.startsWith("--size=")) {
                Integer parsed = parseGridSize(arg.substring("--size=".length()));
                if (parsed != null) {
                    size = parsed;
                } else {
                    System.out.println("Ignoring invalid grid size \"" + arg + "\".");
                }
            } else if (arg.startsWith("--runs=")) {
                Integer parsed = parseRunCount(arg.substring("--runs=".length()));
                if (parsed != null) {
                    runs = parsed;
                } else {
                    System.out.println("Ignoring invalid run count \"" + arg + "\".");
                }
            } else if (!arg.startsWith("-")) {
                positional.add(arg);
            }
        }

        if (size == 0 && !positional.isEmpty()) {
            Integer parsed = parseGridSize(positional.get(0));
            if (parsed != null) {
                size = parsed;
            } else {
                System.out.println("Ignoring invalid grid size \"" + positional.get(0) + "\".");
            }
        }
        if (runs == 0 && positional.size() > 1) {
            Integer parsed = parseRunCount(positional.get(1));
            if (parsed != null) {
                runs = parsed;
            } else {
                System.out.println("Ignoring invalid run count \"" + positional.get(1) + "\".");
            }
        }

        return new Options(size, runs);
    }

    private static int promptForGridSize() {
        for (int attempt = 1; attempt <= 5; attempt++) {
            System.out.printf("Enter grid size (cells per side, %d-%d) [%d]: ",
                    MIN_GRID_SIZE, MAX_GRID_SIZE, DEFAULT_GRID_SIZE);
            System.out.flush();

            String line;
            try {
                line = TERMINAL.readLine();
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

    private static int promptForRunCount() {
        for (int attempt = 1; attempt <= 5; attempt++) {
            System.out.printf("Enter number of runs (%d-%d) [%d]: ",
                    MIN_RUNS, MAX_RUNS, DEFAULT_RUNS);
            System.out.flush();

            String line;
            try {
                line = TERMINAL.readLine();
            } catch (IOException exception) {
                line = null;
            }

            if (line == null) {
                System.out.printf("%nNo terminal input received; using %d run.%n", DEFAULT_RUNS);
                return DEFAULT_RUNS;
            }

            line = line.trim();
            if (line.isEmpty()) {
                return DEFAULT_RUNS;
            }

            Integer parsed = parseRunCount(line);
            if (parsed != null) {
                return parsed;
            }

            System.out.printf("  \"%s\" is not a whole number from %d to %d. Try again.%n",
                    line, MIN_RUNS, MAX_RUNS);
        }

        System.out.printf("Using the default of %d run.%n", DEFAULT_RUNS);
        return DEFAULT_RUNS;
    }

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
}
