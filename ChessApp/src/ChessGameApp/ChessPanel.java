package ChessGameApp;
import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Date: Dec 23 2026
 *
 * Swing UI panel for an independent chess mode, supporting either live gameplay
 * or move-by-move analysis, multi-branch variation trees, and PGN import/export.
 *
 * <p>Designed as a self-contained mode panel so Main can instantiate separate
 * GAME and ANALYSIS panels with independent status bars and
 * preserve each mode's state across launcher navigation.</p>
 *
 * @author Stanley Weng
 */
public class ChessPanel extends JPanel {

    /**
     * Identifies whether the panel operates as a live game board or an analysis board.
     */
    public enum Mode {
        /** Live FIDE gameplay mode with draw offers, repetition/50-move claims, and resignation. */
        GAME,
        /** Interactive review mode with a GameNode variation tree, replay controls, and PGN I/O. */
        ANALYSIS
    }

    /**
     * Represents a single ply node in the Analysis Mode variation tree.
     *
     * <p>The root node represents the starting position (ply 0, moveFromParent = null).
     * Each child list preserves insertion order so children.get(0) acts as the mainline
     * continuation from that node and subsequent entries represent alternative variations.</p>
     */
    private static final class GameNode {
        /** Parent node in the variation tree, or null for the root starting position. */
        final GameNode parent;

        /** Move that transitions from parent into this node, or null at root. */
        final Move moveFromParent;

        /** Standard Algebraic Notation (SAN) label for moveFromParent, or null at root. */
        final String san;

        /** Half-move depth from the starting position (0 at root). */
        final int ply;

        /** Ordered child continuations starting from this node; index 0 is the mainline. */
        final List<GameNode> children = new ArrayList<>();

        /**
         * Creates a variation tree node at the given ply.
         *
         * @param parent parent node, or null for the root node
         * @param moveFromParent move played from parent to reach this node
         * @param san SAN notation string for moveFromParent
         * @param ply half-move depth from the initial board
         */
        GameNode(GameNode parent, Move moveFromParent, String san, int ply) {
            this.parent = parent;
            this.moveFromParent = moveFromParent;
            this.san = san;
            this.ply = ply;
        }

        /**
         * Returns the primary (first-added) child continuation from this node, if any.
         *
         * @return first child GameNode, or null if this node is a leaf
         */
        GameNode mainChild() {
            return children.isEmpty() ? null : children.get(0);
        }

        /**
         * Finds an existing child node matching the given move coordinates and rule flags.
         *
         * @param move candidate move to look up among direct children
         * @return matching child GameNode, or null if not present
         */
        GameNode findChild(Move move) {
            for (GameNode child : children) {
                if (movesEqual(child.moveFromParent, move)) {
                    return child;
                }
            }
            return null;
        }

        /**
         * Returns an existing child for move or appends and returns a newly created child node.
         *
         * <p>Reusing an existing child avoids duplicate branches when the user replays or
         * re-enters an already-explored variation move.</p>
         *
         * @param move move played from this node
         * @param san SAN notation for move
         * @return existing or newly created child GameNode
         */
        GameNode addOrGetChild(Move move, String san) {
            GameNode existing = findChild(move);
            if (existing != null) {
                return existing;
            }
            GameNode created = new GameNode(this, move, san, this.ply + 1);
            children.add(created);
            return created;
        }

        /**
         * Compares two Move instances for structural equality across coordinates and flags.
         *
         * <p>Defined here because Move does not override equals; comparing fields
         * explicitly ensures variation matching works across newly constructed Move objects.</p>
         *
         * @param a first move to compare
         * @param b second move to compare
         * @return true if both moves have identical source, target, and special-move fields
         */
        private static boolean movesEqual(Move a, Move b) {
            if (a == b) return true;
            if (a == null || b == null) return false;
            return a.fromRow == b.fromRow
                && a.fromCol == b.fromCol
                && a.toRow == b.toRow
                && a.toCol == b.toCol
                && a.isCastling == b.isCastling
                && a.isEnPassant == b.isEnPassant
                && a.promotionType == b.promotionType;
        }
    }

    /** Serialization version UID for Swing JPanel compatibility. */
    private static final long serialVersionUID = 1L;

    /** Minimum pixel size for each board square so pieces and click targets remain usable. */
    private static final int MIN_TILE_SIZE = 36;

    /** Preferred pixel size per board square when space is available. */
    private static final int DEFAULT_TILE_SIZE = 76;

    /** Maximum character width per line when formatting exported PGN movetext. */
    private static final int PGN_LINE_LIMIT = 80;

    /** Operating mode of this panel instance (GAME or ANALYSIS). */
    private final Mode mode;

    /** Authoritative live game board used in GAME and as PGN load target. */
    private final ChessBoard liveBoard = new ChessBoard();

    /** Materialized board at the end of the active variation branch in ANALYSIS. */
    private ChessBoard activeBranchBoard = new ChessBoard();

    /** Board snapshot currently rendered on the canvas (may be an earlier ply during review). */
    private ChessBoard displayedBoard = liveBoard;

    /** Root node (ply 0) of the Analysis Mode variation tree. */
    private GameNode analysisRoot = new GameNode(null, null, null, 0);

    /** Currently selected node in the Analysis Mode variation tree. */
    private GameNode currentNode = analysisRoot;

    /** true when the board is rendered from Black's perspective (180-degree rotation). */
    private boolean boardFlipped = false;

    /** Currently viewed half-move index (ply) along the active line. */
    private int viewPly = 0;

    /** External status bar label owned by Main and updated by this panel. */
    private final JLabel statusLabel;

    /** Read-only text area displaying formatted moves (and clickable plies in Analysis Mode). */
    private final JTextArea moveHistoryArea;

    /** Label showing current replay ply, move number, and PGN/live result status in Analysis Mode. */
    private final JLabel plyIndicatorLabel;

    /** Dropdown allowing users to switch between mainline and variation branches in Analysis Mode. */
    private final JComboBox<String> branchComboBox;

    /** Parallel list of GameNode targets corresponding to items in branchComboBox. */
    private final List<GameNode> branchChoices = new ArrayList<>();

    /** Guard flag preventing action listeners from firing while repopulating branchComboBox. */
    private boolean updatingBranchCombo = false;

    /** Replay button to jump to ply 0 (start of branch). */
    private final JButton firstMoveButton;

    /** Replay button to step backward by one ply. */
    private final JButton prevMoveButton;

    /** Replay button to step forward by one ply. */
    private final JButton nextMoveButton;

    /** Replay button to jump to the last ply of the active branch. */
    private final JButton lastMoveButton;

    /** Toggle button that starts or pauses automatic move-by-move replay. */
    private final JButton playToggleButton;

    /** Button that flips board orientation between White and Black perspectives. */
    private final JButton flipBoardButton;

    /** Button that opens a file chooser to load a .pgn file in Analysis Mode. */
    private final JButton uploadPgnButton;

    /** Button that clears analysis branches/PGN state and resets the board. */
    private final JButton clearPgnButton;

    /** Button that exports the current game, branch, or full variation tree to a .pgn file. */
    private final JButton exportPgnButton;

    /** Swing timer driving automatic forward replay along the active branch. */
    private final Timer autoPlayTimer;

    /** Selected piece's row index, or -1 if no piece is currently selected. */
    private int selectedRow = -1;

    /** Selected piece's column index, or -1 if no piece is currently selected. */
    private int selectedCol = -1;

    /** Legal moves available for the currently selected piece. */
    private List<Move> currentLegalMoves = Collections.emptyList();

    /** true once the game has reached a decisive or drawn ending. */
    private boolean gameOver = false;

    /** Prevents showing the end-of-game dialog more than once for the same finished game. */
    private boolean gameOverPromptShown = false;

    /** Tracks whether the user declined a threefold repetition draw prompt on the current streak. */
    private boolean threefoldPromptDeclined = false;

    /** Tracks whether the user declined a 50-move rule draw prompt on the current streak. */
    private boolean fiftyMovePromptDeclined = false;

    /** Repetition count at which threefold repetition was last declined so re-prompts wait for another 3x. */
    private int lastDeclinedThreefoldCount = 0;

    /** Half-move clock at which the 50-move draw was last declined so re-prompts wait another 100 half-moves. */
    private int lastDeclinedFiftyMoveClock = 0;

    /** Callback invoked when the user chooses to return to the launcher screen. */
    private Runnable returnToLauncher = () -> { };

    /** Callback invoked when starting a fresh game after a game-over dialog. */
    private Runnable onNewGame = this::resetGame;

    /**
     * Constructs a chess panel configured for the given mode and bound to a status label.
     *
     * @param mode operating mode (GAME or ANALYSIS)
     * @param statusLabel shared status label updated as moves or game states change
     */
    @SuppressWarnings("unused")
    public ChessPanel(Mode mode, JLabel statusLabel) {
        // Default to Mode.GAME if null is passed so the panel always has a valid operating mode.
        this.mode = (mode != null) ? mode : Mode.GAME;
        this.statusLabel = statusLabel;
        setLayout(new BorderLayout());

        BoardCanvas boardCanvas = new BoardCanvas();
        JPanel boardWrapper = new JPanel(new BorderLayout());
        // Dark neutral frame around the board keeps visual focus on square/piece contrast.
        boardWrapper.setBackground(new Color(45, 45, 48));
        boardWrapper.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        boardWrapper.add(boardCanvas, BorderLayout.CENTER);
        add(boardWrapper, BorderLayout.CENTER);

        moveHistoryArea = new JTextArea(18, 26);
        moveHistoryArea.setEditable(false);
        moveHistoryArea.setFont(new Font("Monospaced", Font.PLAIN, 13));
        moveHistoryArea.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));

        branchComboBox = new JComboBox<>();
        branchComboBox.setToolTipText("Switch between variations from the current position or active branch");
        branchComboBox.addActionListener(e -> {
            // Ignore programmatic item updates so rebuilding the combo box does not trigger a jump.
            if (updatingBranchCombo || this.mode != Mode.ANALYSIS) return;
            int idx = branchComboBox.getSelectedIndex();
            if (idx >= 0 && idx < branchChoices.size()) {
                stopAutoPlay();
                jumpToNode(branchChoices.get(idx));
            }
        });

        firstMoveButton = new JButton("|<");
        prevMoveButton = new JButton("<");
        nextMoveButton = new JButton(">");
        lastMoveButton = new JButton(">|");
        playToggleButton = new JButton("Play");
        flipBoardButton = new JButton("Flip");
        uploadPgnButton = new JButton("Upload PGN");
        clearPgnButton = new JButton("Clear PGN");
        exportPgnButton = new JButton("Save PGN");

        firstMoveButton.setToolTipText("Jump to the start of the line (Home)");
        prevMoveButton.setToolTipText("Step back one move (Left Arrow)");
        nextMoveButton.setToolTipText("Step forward one move (Right Arrow)");
        lastMoveButton.setToolTipText("Jump to the end of the current branch (End)");
        playToggleButton.setToolTipText("Play or pause automatic move replay along current branch");
        flipBoardButton.setToolTipText("Flip board orientation");
        uploadPgnButton.setToolTipText("Load a .pgn file into Analysis Mode");
        clearPgnButton.setToolTipText("Clear analysis branches/PGN and reset board");
        exportPgnButton.setToolTipText("Save PGN for the current branch");

        firstMoveButton.addActionListener(e -> goToPly(0));
        prevMoveButton.addActionListener(e -> goToPly(viewPly - 1));
        nextMoveButton.addActionListener(e -> goToPly(viewPly + 1));
        lastMoveButton.addActionListener(e -> goToPly(getActiveBranchTotalPlies()));
        playToggleButton.addActionListener(e -> toggleAutoPlay());
        flipBoardButton.addActionListener(e -> flipBoard());
        uploadPgnButton.addActionListener(e -> promptUploadPgn());
        clearPgnButton.addActionListener(e -> resetGame());
        exportPgnButton.addActionListener(e -> exportPgnFile());

        // 650 ms per ply gives a smooth, readable pace for watching games or lines replay.
        autoPlayTimer = new Timer(650, e -> {
            if (viewPly < getActiveBranchTotalPlies()) {
                goToPly(viewPly + 1);
            } else {
                stopAutoPlay();
            }
        });

        plyIndicatorLabel = new JLabel("Start (Ply 0 / 0)", SwingConstants.CENTER);
        plyIndicatorLabel.setFont(new Font("SansSerif", Font.BOLD, 12));
        plyIndicatorLabel.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));

        if (this.mode == Mode.ANALYSIS) {
            moveHistoryArea.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    // Convert click coordinates into character offset so clicking any SAN token jumps to that ply.
                    int ply = plyIndexAtOffset(moveHistoryArea.viewToModel2D(e.getPoint()));
                    if (ply >= 0) {
                        stopAutoPlay();
                        goToPly(ply);
                    }
                }
            });

            JPanel branchPanel = new JPanel(new BorderLayout(4, 0));
            branchPanel.setBorder(BorderFactory.createEmptyBorder(2, 6, 4, 6));
            branchPanel.add(new JLabel("Branch:"), BorderLayout.WEST);
            branchPanel.add(branchComboBox, BorderLayout.CENTER);

            JPanel navRow = new JPanel(new FlowLayout(FlowLayout.CENTER, 4, 2));
            navRow.add(firstMoveButton);
            navRow.add(prevMoveButton);
            navRow.add(playToggleButton);
            navRow.add(nextMoveButton);
            navRow.add(lastMoveButton);

            JPanel analysisRow = new JPanel(new FlowLayout(FlowLayout.CENTER, 4, 2));
            analysisRow.add(flipBoardButton);
            analysisRow.add(uploadPgnButton);
            analysisRow.add(clearPgnButton);
            analysisRow.add(exportPgnButton);

            JPanel topHistory = new JPanel(new BorderLayout());
            topHistory.add(branchPanel, BorderLayout.NORTH);
            topHistory.add(new JScrollPane(moveHistoryArea), BorderLayout.CENTER);

            JPanel replayControls = new JPanel(new BorderLayout());
            replayControls.add(plyIndicatorLabel, BorderLayout.NORTH);
            replayControls.add(navRow, BorderLayout.CENTER);
            replayControls.add(analysisRow, BorderLayout.SOUTH);

            JPanel historyPanel = new JPanel(new BorderLayout());
            historyPanel.setBorder(BorderFactory.createTitledBorder("Analysis Branches & Moves"));
            historyPanel.add(topHistory, BorderLayout.CENTER);
            historyPanel.add(replayControls, BorderLayout.SOUTH);
            add(historyPanel, BorderLayout.EAST);

            installAnalysisNavigationKeys();
        } else {
            JPanel historyPanel = new JPanel(new BorderLayout());
            historyPanel.setBorder(BorderFactory.createTitledBorder("Move History"));
            historyPanel.add(new JScrollPane(moveHistoryArea), BorderLayout.CENTER);
            add(historyPanel, BorderLayout.EAST);
        }

        updateMoveHistoryView();
        refreshStatus();
        updateReplayControls();
    }

    /**
     * Returns the operating mode of this panel.
     *
     * @return GAME or ANALYSIS
     */
    public Mode getMode() {
        return mode;
    }

    /**
     * Flips the visual orientation of the board and redraws the canvas.
     */
    public void flipBoard() {
        boardFlipped = !boardFlipped;
        repaint();
    }

    /**
     * Binds Left/Right arrow and Home/End keys for quick ply navigation in Analysis Mode.
     *
     * <p>Uses WHEN_IN_FOCUSED_WINDOW so navigation keys still work even if focus is
     * on a button or scroll pane rather than the board canvas itself.</p>
     */
    private void installAnalysisNavigationKeys() {
        InputMap im = getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
        ActionMap am = getActionMap();

        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, 0), "prevPly");
        am.put("prevPly", new AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                goToPly(viewPly - 1);
            }
        });

        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, 0), "nextPly");
        am.put("nextPly", new AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                goToPly(viewPly + 1);
            }
        });

        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_HOME, 0), "firstPly");
        am.put("firstPly", new AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                goToPly(0);
            }
        });

        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_END, 0), "lastPly");
        am.put("lastPly", new AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                goToPly(getActiveBranchTotalPlies());
            }
        });
    }

    /**
     * Opens a file chooser dialog in Analysis Mode to load a .pgn game file.
     */
    public void promptUploadPgn() {
        // Restrict PGN upload to Analysis Mode so live games are not unexpectedly replaced.
        if (mode != Mode.ANALYSIS) return;
        stopAutoPlay();
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Select a PGN Game File");
        chooser.setFileFilter(new FileNameExtensionFilter("Portable Game Notation (*.pgn)", "pgn"));
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            File selected = chooser.getSelectedFile();
            try {
                String content = Files.readString(selected.toPath(), StandardCharsets.UTF_8);
                ChessBoard.PgnLoadResult loadResult = loadPgnText(content);
                if (loadResult.stoppedEarly()) {
                    JOptionPane.showMessageDialog(
                        this,
                        "Loaded " + loadResult.loadedPlies()
                            + " half-moves before stopping at an unrecognized token: \""
                            + loadResult.invalidToken() + "\".",
                        "Partial PGN Load",
                        JOptionPane.WARNING_MESSAGE
                    );
                }
            } catch (IOException ex) {
                JOptionPane.showMessageDialog(
                    this,
                    "Could not read PGN file:\n" + ex.getMessage(),
                    "Upload Error",
                    JOptionPane.ERROR_MESSAGE
                );
            }
        }
    }

    /**
     * Maps a character offset inside moveHistoryArea to its 1-based ply index, or -1.
     *
     * @param offset character index in moveHistoryArea text
     * @return 1-based ply index of the clicked move token, or -1 if not on a move token
     */
    private int plyIndexAtOffset(int offset) {
        String text = moveHistoryArea.getText();
        if (text == null || text.isEmpty() || offset < 0 || offset >= text.length()) {
            return -1;
        }

        int totalPlies = getActiveBranchTotalPlies();
        int ply = 0;
        int i = 0;
        int n = text.length();

        while (i < n && ply < totalPlies) {
            while (i < n && Character.isWhitespace(text.charAt(i))) i++;
            if (i >= n) break;

            int start = i;
            while (i < n && !Character.isWhitespace(text.charAt(i))) i++;
            String token = text.substring(start, i);

            // Skip move numbers and result markers so only actual move tokens increment ply.
            if (token.matches("\\d+\\.+") || "1-0".equals(token) || "0-1".equals(token)
                || "1/2-1/2".equals(token) || "*".equals(token)) {
                continue;
            }

            ply++;
            if (offset >= start && offset < i) return ply;
        }
        return -1;
    }

    /**
     * Resets declined draw-claim tracking so new repetition or 50-move streaks can prompt again.
     */
    private void resetDrawPromptState() {
        threefoldPromptDeclined = false;
        fiftyMovePromptDeclined = false;
        lastDeclinedThreefoldCount = 0;
        lastDeclinedFiftyMoveClock = 0;
    }

    /**
     * Sets the action executed when returning to the main launcher screen.
     *
     * @param returnToLauncher callback to run on launcher navigation (defaults to no-op if null)
     */
    public void setReturnToLauncher(Runnable returnToLauncher) {
        this.returnToLauncher = (returnToLauncher != null) ? returnToLauncher : () -> { };
    }

    /**
     * Sets the action executed when starting a new game after a game-over dialog.
     *
     * @param onNewGame callback to run for a new game (defaults to resetGame if null)
     */
    public void setOnNewGame(Runnable onNewGame) {
        this.onNewGame = (onNewGame != null) ? onNewGame : this::resetGame;
    }

    /**
     * Loads PGN move text into liveBoard, synchronizes the Analysis variation tree, and refreshes the UI.
     *
     * @param pgnText raw PGN string to parse and load
     * @return result summary from loadPgnMoves
     */
    public ChessBoard.PgnLoadResult loadPgnText(String pgnText) {
        stopAutoPlay();
        ChessBoard.PgnLoadResult result = liveBoard.loadPgnMoves(pgnText);
        rebuildAnalysisTreeFromLiveBoard();
        viewPly = getActiveBranchTotalPlies();
        displayedBoard = activeBranchBoard;
        gameOverPromptShown = gameOver;
        resetDrawPromptState();
        clearSelection();
        updateMoveHistoryView();
        refreshStatus();
        updateReplayControls();
        repaint();
        return result;
    }

    /**
     * Rebuilds the Analysis variation tree so the loaded PGN becomes the mainline (branch 0).
     */
    private void rebuildAnalysisTreeFromLiveBoard() {
        analysisRoot = new GameNode(null, null, null, 0);
        GameNode cursor = analysisRoot;
        List<Move> moves = getPlayedMovesFromBoard(liveBoard);
        List<String> sans = liveBoard.getMoveHistory();

        ChessBoard walker = new ChessBoard();
        for (int i = 0; i < moves.size(); i++) {
            Move m = moves.get(i);
            String san = (i < sans.size()) ? sans.get(i) : formatMoveFallback(walker, m);
            cursor = cursor.addOrGetChild(m, san);
            walker.makeMove(m);
        }

        currentNode = cursor;
        syncActiveBranchBoardToCurrentNode();
    }

    /**
     * Reconstructs the sequence of Move objects played on a ChessBoard.
     *
     * <p>Infers each Move by comparing legal moves from ply k - 1 against the
     * position at ply k because ChessBoard exposes SAN history rather than raw moves.</p>
     *
     * @param board board whose move sequence should be reconstructed
     * @return ordered list of played Move objects
     */
    private List<Move> getPlayedMovesFromBoard(ChessBoard board) {
        List<Move> list = new ArrayList<>();
        int total = board.getTotalMoves();
        for (int ply = 1; ply <= total; ply++) {
            ChessBoard before = board.boardAtPly(ply - 1);
            ChessBoard after = board.boardAtPly(ply);
            Move found = inferMoveBetween(before, after);
            if (found != null) {
                list.add(found);
            }
        }
        return list;
    }

    /**
     * Finds the single legal move from before that produces the piece placement and turn of after.
     *
     * @param before board state prior to one move
     * @param after board state immediately after one move
     * @return matching legal Move, or null if none matches
     */
    private Move inferMoveBetween(ChessBoard before, ChessBoard after) {
        for (int r = 0; r < ChessBoard.SIZE; r++) {
            for (int c = 0; c < ChessBoard.SIZE; c++) {
                Piece p = before.getPiece(r, c);
                if (p != null && p.isWhite == before.whiteToMove) {
                    for (Move candidate : before.getLegalMovesForPiece(r, c)) {
                        ChessBoard test = before.copy();
                        test.makeMove(candidate);
                        if (boardsEqualGridAndTurn(test, after)) {
                            return candidate;
                        }
                    }
                }
            }
        }
        return null;
    }

    /**
     * Checks whether two boards have matching side to move and identical piece types and colors on every square.
     *
     * @param a first board to compare
     * @param b second board to compare
     * @return true if turn and 8x8 piece placement match
     */
    private boolean boardsEqualGridAndTurn(ChessBoard a, ChessBoard b) {
        if (a.whiteToMove != b.whiteToMove) return false;
        for (int r = 0; r < ChessBoard.SIZE; r++) {
            for (int c = 0; c < ChessBoard.SIZE; c++) {
                Piece pa = a.getPiece(r, c);
                Piece pb = b.getPiece(r, c);
                if (pa == null && pb == null) continue;
                if (pa == null || pb == null) return false;
                if (pa.type != pb.type || pa.isWhite != pb.isWhite) return false;
            }
        }
        return true;
    }

    /**
     * Formats a move as coordinate notation (e.g., e2e4) when a SAN string is unavailable.
     *
     * @param board board context before the move
     * @param m move to format as a fallback label
     * @return coordinate move string
     */
    private String formatMoveFallback(ChessBoard board, Move m) {
        char f1 = (char) ('a' + m.fromCol);
        int r1 = ChessBoard.SIZE - m.fromRow;
        char f2 = (char) ('a' + m.toCol);
        int r2 = ChessBoard.SIZE - m.toRow;
        return "" + f1 + r1 + f2 + r2;
    }

    /**
     * Prompts the user to save the current branch (or full variation tree in Analysis Mode) as a PGN file.
     */
    public void exportPgnFile() {
        stopAutoPlay();

        boolean exportFullTree = false;
        if (mode == Mode.ANALYSIS && treeHasVariations(analysisRoot)) {
            String[] saveOptions = {"Current Branch", "All Variations (Tree)"};
            int scopeChoice = JOptionPane.showOptionDialog(
                this,
                "Multiple analysis branches exist.\nWhich PGN would you like to save?",
                "Save PGN Scope",
                JOptionPane.DEFAULT_OPTION,
                JOptionPane.QUESTION_MESSAGE,
                null,
                saveOptions,
                saveOptions[0]
            );
            // Closing the dialog without choosing a scope cancels the export cleanly.
            if (scopeChoice == JOptionPane.CLOSED_OPTION) return;
            exportFullTree = (scopeChoice == 1);
        }

        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle(mode == Mode.ANALYSIS ? "Save Current Branch PGN" : "Export Game as PGN");
        chooser.setFileFilter(new FileNameExtensionFilter("Portable Game Notation (*.pgn)", "pgn"));
        chooser.setSelectedFile(new File(mode == Mode.ANALYSIS ? "chess-branch.pgn" : "chess-game.pgn"));

        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;

        File targetFile = chooser.getSelectedFile();
        // Append .pgn automatically so saved files match the PGN filter even if omitted by the user.
        if (!targetFile.getName().toLowerCase().endsWith(".pgn")) {
            targetFile = new File(targetFile.getParentFile(), targetFile.getName() + ".pgn");
        }

        if (targetFile.exists()) {
            int overwrite = JOptionPane.showConfirmDialog(
                this,
                "The file \"" + targetFile.getName() + "\" already exists.\nDo you want to replace it?",
                "Confirm Overwrite",
                JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE
            );
            if (overwrite != JOptionPane.YES_OPTION) return;
        }

        String dateString = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy.MM.dd"));
        String pgnContent = buildPgnDocumentForCurrentState(dateString, exportFullTree);

        try {
            Files.writeString(targetFile.toPath(), pgnContent, StandardCharsets.UTF_8);
            String scopeLabel = (mode == Mode.ANALYSIS)
                ? (exportFullTree ? "all variations" : "current branch")
                : "game";
            statusLabel.setText("Exported " + scopeLabel + " PGN to " + targetFile.getName() + " | " + buildStatusSuffix());
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(
                this,
                "Could not save PGN file:\n" + ex.getMessage(),
                "Export Error",
                JOptionPane.ERROR_MESSAGE
            );
        }
    }

    /**
     * Builds the complete PGN document (Seven Tag Roster headers plus movetext) for the active mode and scope.
     *
     * @param dateString formatted PGN date (yyyy.MM.dd)
     * @param exportFullTree true to include all variations in Analysis Mode, false for active branch only
     * @return formatted PGN document text
     */
    private String buildPgnDocumentForCurrentState(String dateString, boolean exportFullTree) {
        if (mode != Mode.ANALYSIS) {
            return liveBoard.toPgnDocument("FIDE Chess Game", "FIDE Chess App", dateString, "White", "Black");
        }

        ChessBoard branchBoard = buildBoardForCurrentBranchEnd();
        String resultToken = branchBoard.getLiveBoardResultToken();
        String moveText = exportFullTree ? buildFullTreePgnMoveText(branchBoard) : buildCurrentBranchPgnMoveText(branchBoard);

        StringBuilder sb = new StringBuilder();
        sb.append("[Event \"").append(exportFullTree ? "FIDE Analysis Tree" : "FIDE Analysis Branch").append("\"]\n");
        sb.append("[Site \"FIDE Chess App\"]\n");
        sb.append("[Date \"").append(dateString).append("\"]\n");
        sb.append("[Round \"-\"]\n");
        sb.append("[White \"White\"]\n");
        sb.append("[Black \"Black\"]\n");
        sb.append("[Result \"").append(resultToken).append("\"]\n\n");
        sb.append(moveText).append("\n");
        return sb.toString();
    }

    /**
     * Builds PGN movetext from root to the leaf at the end of the active branch.
     *
     * @param branchEndBoard materialized board at the end of the active branch
     * @return line-wrapped SAN movetext ending with the branch result token
     */
    private String buildCurrentBranchPgnMoveText(ChessBoard branchEndBoard) {
        List<GameNode> path = getActiveBranchPathToEnd();
        StringBuilder sb = new StringBuilder();
        int[] lineLen = {0};

        for (int i = 1; i < path.size(); i++) {
            GameNode node = path.get(i);
            int plyZeroBased = i - 1;
            String token;
            if (plyZeroBased % 2 == 0) {
                token = ((plyZeroBased / 2) + 1) + ". " + node.san;
            } else {
                token = node.san;
            }
            appendWrappedToken(sb, lineLen, token);
        }

        appendWrappedToken(sb, lineLen, branchEndBoard.getLiveBoardResultToken());
        return sb.toString();
    }

    /**
     * Builds PGN movetext including parenthesized sidetracks across the variation tree.
     *
     * @param branchEndBoard materialized board at the end of the active branch
     * @return line-wrapped PGN movetext with variations and result token
     */
    private String buildFullTreePgnMoveText(ChessBoard branchEndBoard) {
        StringBuilder sb = new StringBuilder();
        int[] lineLen = {0};
        appendTreeTokens(analysisRoot, sb, lineLen, true);
        appendWrappedToken(sb, lineLen, branchEndBoard.getLiveBoardResultToken());
        return sb.toString();
    }

    /**
     * Recursively emits mainline moves and parenthesized alternative branches starting at node.
     *
     * @param node current variation tree node being traversed
     * @param sb accumulator for PGN movetext
     * @param lineLen single-element array tracking current line length for 80-column wrapping
     * @param needMoveNumForNext true if Black's next move needs an explicit N... number
     */
    private void appendTreeTokens(GameNode node, StringBuilder sb, int[] lineLen, boolean needMoveNumForNext) {
        if (node.children.isEmpty()) return;

        GameNode mainChild = node.children.get(0);
        int plyZero = mainChild.ply - 1;
        boolean whiteMove = (plyZero % 2 == 0);
        int moveNum = (plyZero / 2) + 1;

        String mainToken = whiteMove
            ? (moveNum + ". " + mainChild.san)
            : (needMoveNumForNext ? (moveNum + "... " + mainChild.san) : mainChild.san);
        appendWrappedToken(sb, lineLen, mainToken);

        // Emit alternate branches from this same parent node inside parentheses
        for (int i = 1; i < node.children.size(); i++) {
            GameNode sidetrack = node.children.get(i);
            int sPlyZero = sidetrack.ply - 1;
            boolean sWhite = (sPlyZero % 2 == 0);
            int sMoveNum = (sPlyZero / 2) + 1;

            appendWrappedToken(sb, lineLen, "(");
            String firstAlt = sWhite ? (sMoveNum + ". " + sidetrack.san) : (sMoveNum + "... " + sidetrack.san);
            appendWrappedToken(sb, lineLen, firstAlt);
            appendSublineAfterNode(sidetrack, sb, lineLen);
            appendWrappedToken(sb, lineLen, ")");
        }

        // After closing a variation, Black's next mainline move needs "N..." so readers know it is Black's turn.
        boolean nextNeedsBlackNum = !node.children.subList(1, node.children.size()).isEmpty();
        appendTreeTokens(mainChild, sb, lineLen, nextNeedsBlackNum);
    }

    /**
     * Appends the continuation following a sidetrack node, including any nested sub-variations.
     *
     * @param startNode first node of a variation branch
     * @param sb accumulator for PGN movetext
     * @param lineLen single-element array tracking current line length for 80-column wrapping
     */
    private void appendSublineAfterNode(GameNode startNode, StringBuilder sb, int[] lineLen) {
        GameNode curr = startNode;
        while (!curr.children.isEmpty()) {
            GameNode next = curr.children.get(0);
            int plyZero = next.ply - 1;
            boolean whiteMove = (plyZero % 2 == 0);
            int moveNum = (plyZero / 2) + 1;

            String tok = whiteMove ? (moveNum + ". " + next.san) : next.san;
            appendWrappedToken(sb, lineLen, tok);

            for (int i = 1; i < curr.children.size(); i++) {
                GameNode alt = curr.children.get(i);
                int aPlyZero = alt.ply - 1;
                boolean aWhite = (aPlyZero % 2 == 0);
                int aMoveNum = (aPlyZero / 2) + 1;

                appendWrappedToken(sb, lineLen, "(");
                String firstAlt = aWhite ? (aMoveNum + ". " + alt.san) : (aMoveNum + "... " + alt.san);
                appendWrappedToken(sb, lineLen, firstAlt);
                appendSublineAfterNode(alt, sb, lineLen);
                appendWrappedToken(sb, lineLen, ")");
            }
            curr = next;
        }
    }

    /**
     * Appends a PGN token while wrapping lines before exceeding PGN_LINE_LIMIT.
     *
     * @param sb target PGN movetext builder
     * @param lineLength single-element array tracking current line width
     * @param token token to append
     */
    private void appendWrappedToken(StringBuilder sb, int[] lineLength, String token) {
        if (token == null || token.isEmpty()) return;
        if (sb.length() == 0) {
            sb.append(token);
            lineLength[0] = token.length();
        } else if (lineLength[0] + 1 + token.length() > PGN_LINE_LIMIT) {
            sb.append('\n').append(token);
            lineLength[0] = token.length();
        } else {
            sb.append(' ').append(token);
            lineLength[0] += 1 + token.length();
        }
    }

    /**
     * Checks whether any node in the variation tree has more than one child branch.
     *
     * @param node root or subtree node to inspect
     * @return true if at least one branching point exists in the tree
     */
    private boolean treeHasVariations(GameNode node) {
        if (node.children.size() > 1) return true;
        for (GameNode child : node.children) {
            if (treeHasVariations(child)) return true;
        }
        return false;
    }

    /**
     * Returns nodes from root down to the end of the active branch (following mainChild() past currentNode).
     *
     * <p>Extending past currentNode along mainChild lets the user step
     * back and forward along an existing branch without losing the moves already played on it.</p>
     *
     * @return ordered list of GameNode entries from root to branch leaf
     */
    private List<GameNode> getActiveBranchPathToEnd() {
        List<GameNode> prefix = new ArrayList<>();
        GameNode walk = currentNode;
        while (walk != null) {
            prefix.add(walk);
            walk = walk.parent;
        }
        Collections.reverse(prefix);

        GameNode tail = currentNode.mainChild();
        while (tail != null) {
            prefix.add(tail);
            tail = tail.mainChild();
        }
        return prefix;
    }

    /**
     * Returns the total number of half-moves (plies) along the active branch or live game.
     *
     * @return total available plies
     */
    private int getActiveBranchTotalPlies() {
        if (mode != Mode.ANALYSIS) return liveBoard.getTotalMoves();
        List<GameNode> path = getActiveBranchPathToEnd();
        return Math.max(0, path.size() - 1);
    }

    /**
     * Materializes a fresh ChessBoard by replaying moves along the active branch to its end.
     *
     * @return board positioned at the end of the active branch
     */
    private ChessBoard buildBoardForCurrentBranchEnd() {
        ChessBoard board = new ChessBoard();
        List<GameNode> path = getActiveBranchPathToEnd();
        for (int i = 1; i < path.size(); i++) {
            Move m = path.get(i).moveFromParent;
            if (m != null) {
                board.makeMove(m);
            }
        }
        return board;
    }

    /**
     * Updates activeBranchBoard to the end of the active branch and sets displayedBoard
     * to the board snapshot at viewPly.
     */
    private void syncActiveBranchBoardToCurrentNode() {
        activeBranchBoard = buildBoardForCurrentBranchEnd();
        int maxPly = getActiveBranchTotalPlies();
        viewPly = Math.max(0, Math.min(viewPly, maxPly));
        // Reuse activeBranchBoard directly at the leaf to avoid an extra replay copy.
        displayedBoard = (viewPly == maxPly) ? activeBranchBoard : activeBranchBoard.boardAtPly(viewPly);
    }

    /**
     * Moves Analysis Mode selection to targetNode, updates board snapshots, and refreshes UI controls.
     *
     * @param targetNode destination GameNode in the variation tree
     */
    private void jumpToNode(GameNode targetNode) {
        if (mode != Mode.ANALYSIS || targetNode == null) return;
        clearSelection();
        currentNode = targetNode;
        viewPly = targetNode.ply;
        syncActiveBranchBoardToCurrentNode();
        updateMoveHistoryView();
        refreshStatus();
        updateReplayControls();
        repaint();
    }

    /**
     * Navigates Analysis Mode to a clamped half-move index along the active branch.
     *
     * @param targetPly desired half-move index (0 for start)
     */
    public void goToPly(int targetPly) {
        if (mode != Mode.ANALYSIS) return;
        List<GameNode> branchPath = getActiveBranchPathToEnd();
        int maxPly = Math.max(0, branchPath.size() - 1);
        int clamped = Math.max(0, Math.min(targetPly, maxPly));
        clearSelection();

        viewPly = clamped;
        currentNode = branchPath.get(clamped);
        displayedBoard = (viewPly == maxPly) ? activeBranchBoard : activeBranchBoard.boardAtPly(viewPly);

        if (viewPly >= maxPly) stopAutoPlay();

        updateMoveHistoryView();
        refreshStatus();
        updateReplayControls();
        repaint();
    }

    /**
     * Starts or pauses automatic forward replay along the active Analysis branch.
     */
    private void toggleAutoPlay() {
        if (autoPlayTimer.isRunning()) {
            stopAutoPlay();
        } else {
            if (getActiveBranchTotalPlies() == 0) return;
            // Restart from ply 0 if already at the end so pressing Play always replays moves.
            if (viewPly >= getActiveBranchTotalPlies()) goToPly(0);
            playToggleButton.setText("Pause");
            autoPlayTimer.start();
        }
    }

    /**
     * Stops automatic replay if running and resets the toggle button label to "Play".
     */
    private void stopAutoPlay() {
        if (autoPlayTimer.isRunning()) autoPlayTimer.stop();
        playToggleButton.setText("Play");
    }

    /**
     * Checks whether Analysis Mode is currently inspecting a ply earlier than the active branch end.
     *
     * @return true if reviewing a prior ply in Analysis Mode
     */
    private boolean isViewingHistory() {
        if (mode != Mode.ANALYSIS) return false;
        return viewPly < getActiveBranchTotalPlies();
    }

    /**
     * Prompts the opponent to accept or decline a mutual draw offer and applies the outcome if agreed.
     */
    public void proposeDraw() {
        if (mode != Mode.ANALYSIS && gameOver) return;
        stopAutoPlay();
        clearSelection();
        repaint();

        String proposer = liveBoard.whiteToMove ? "White" : "Black";
        String opponent = liveBoard.whiteToMove ? "Black" : "White";

        int choice = JOptionPane.showConfirmDialog(
            this,
            proposer + " proposes a draw.\n" + opponent + ", do you agree to a draw?",
            "Draw Offer",
            JOptionPane.YES_NO_OPTION,
            JOptionPane.QUESTION_MESSAGE
        );

        if (choice == JOptionPane.YES_OPTION) {
            finishAsDraw("mutual agreement");
        } else {
            statusLabel.setText(opponent + " declined the draw offer. " + liveBoard.getGameStatus()
                + " | " + buildStatusSuffix());
        }
    }

    /**
     * Prompts the side to move to confirm resignation and ends the game in favor of the opponent.
     */
    public void resignGame() {
        if (mode != Mode.GAME || gameOver || liveBoard.isResigned()) return;
        stopAutoPlay();
        clearSelection();
        repaint();

        boolean resigningWhite = liveBoard.whiteToMove;
        String resigningSide = resigningWhite ? "White" : "Black";
        String winnerSide = resigningWhite ? "Black" : "White";

        int choice = JOptionPane.showConfirmDialog(
            this,
            resigningSide + ", are you sure you want to resign?\n" + winnerSide + " will win the game.",
            "Confirm Resignation",
            JOptionPane.YES_NO_OPTION,
            JOptionPane.WARNING_MESSAGE
        );

        if (choice != JOptionPane.YES_OPTION) return;

        liveBoard.resign(resigningWhite);
        viewPly = liveBoard.getTotalMoves();
        displayedBoard = liveBoard;
        gameOver = true;
        gameOverPromptShown = true;

        updateMoveHistoryView();
        refreshStatus();
        updateReplayControls();
        repaint();

        String message = resigningSide + " resigned. " + winnerSide + " wins!\nFIDE Score (White - Black): "
            + liveBoard.getFormattedFideScore();
        Object[] options = {"New Game", "Exit"};
        int afterChoice = JOptionPane.showOptionDialog(
            this, message, "Game Over - Resignation",
            JOptionPane.DEFAULT_OPTION, JOptionPane.INFORMATION_MESSAGE,
            null, options, options[0]
        );

        if (afterChoice == 0) onNewGame.run();
        else if (afterChoice == 1) returnToLauncher.run();
    }

    /**
     * Handles selecting a piece or executing a legal move when the user clicks board square (row, col).
     *
     * @param row clicked board row index (0 = rank 8, 7 = rank 1)
     * @param col clicked board column index (0 = file a, 7 = file h)
     */
    private void handleSquareClick(int row, int col) {
        if (mode == Mode.GAME && gameOver) return;
        stopAutoPlay();

        if (selectedRow != -1) {
            Move chosen = findMatchingMove(row, col);
            if (chosen != null) {
                Move finalMove = promptPromotionIfNeeded(chosen);

                if (mode == Mode.ANALYSIS) {
                    // Build the exact board at currentNode so SAN disambiguation and check suffixes
                    // match the node being branched from rather than a later ply on the branch.
                    ChessBoard boardAtCurrentNode = buildBoardAtNode(currentNode);
                    String san = computeSanForMove(boardAtCurrentNode, finalMove);
                    currentNode = currentNode.addOrGetChild(finalMove, san);
                    viewPly = currentNode.ply;
                    syncActiveBranchBoardToCurrentNode();
                } else {
                    liveBoard.makeMove(finalMove);
                    viewPly = liveBoard.getTotalMoves();
                    displayedBoard = liveBoard;
                }

                clearSelection();
                updateMoveHistoryView();
                refreshStatus();
                updateReplayControls();
                repaint();

                if (mode == Mode.GAME) {
                    if (!gameOver) checkClaimableDraws();
                    checkGameOverDialogIfNeeded();
                }
                return;
            }
        }

        Piece clicked = displayedBoard.getPiece(row, col);
        if (clicked != null && clicked.isWhite == displayedBoard.whiteToMove) {
            selectedRow = row;
            selectedCol = col;
            currentLegalMoves = displayedBoard.getLegalMovesForPiece(row, col);
        } else {
            clearSelection();
        }
        repaint();
    }

    /**
     * Replays moves along the ancestor chain from analysisRoot to target.
     *
     * @param target node whose board position should be reconstructed
     * @return board positioned at target
     */
    private ChessBoard buildBoardAtNode(GameNode target) {
        List<GameNode> chain = new ArrayList<>();
        GameNode walk = target;
        while (walk != null) {
            chain.add(walk);
            walk = walk.parent;
        }
        Collections.reverse(chain);

        ChessBoard b = new ChessBoard();
        for (int i = 1; i < chain.size(); i++) {
            Move m = chain.get(i).moveFromParent;
            if (m != null) {
                b.makeMove(m);
            }
        }
        return b;
    }

    /**
     * Computes the SAN notation for move starting from positionBeforeMove.
     *
     * @param positionBeforeMove board state before move is applied
     * @param move legal move to format in SAN
     * @return SAN string, or a coordinate fallback if no history entry was recorded
     */
    private String computeSanForMove(ChessBoard positionBeforeMove, Move move) {
        ChessBoard sim = positionBeforeMove.copy();
        int beforeCount = sim.getMoveHistory().size();
        sim.makeMove(move);
        List<String> hist = sim.getMoveHistory();
        if (hist.size() > beforeCount) {
            return hist.get(beforeCount);
        }
        return formatMoveFallback(positionBeforeMove, move);
    }

    /**
     * Refreshes moveHistoryArea and the Analysis Mode branch selector.
     */
    private void updateMoveHistoryView() {
        if (mode == Mode.ANALYSIS) {
            moveHistoryArea.setText(buildCurrentBranchMoveListText());
        } else {
            moveHistoryArea.setText(liveBoard.getPgnMoveText());
        }
        moveHistoryArea.setCaretPosition(moveHistoryArea.getDocument().getLength());
        refreshBranchComboBox();
    }

    /**
     * Formats the active Analysis branch's move list with bracketed highlighting on currentNode.
     *
     * @return formatted multi-line move list for the active branch
     */
    private String buildCurrentBranchMoveListText() {
        List<GameNode> path = getActiveBranchPathToEnd();
        if (path.size() <= 1) {
            return "(Start of branch)";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i < path.size(); i++) {
            GameNode node = path.get(i);
            int plyZero = i - 1;
            String marker = (node == currentNode) ? "[" + node.san + "]" : node.san;
            if (plyZero % 2 == 0) {
                if (sb.length() > 0) sb.append('\n');
                sb.append((plyZero / 2) + 1).append(". ").append(marker);
            } else {
                sb.append(' ').append(marker);
            }
        }
        return sb.toString();
    }

    /**
     * Populates branchComboBox with choices from the nearest fork node and selects the active branch.
     */
    private void refreshBranchComboBox() {
        if (mode != Mode.ANALYSIS) return;
        updatingBranchCombo = true;
        try {
            branchChoices.clear();
            branchComboBox.removeAllItems();

            // Show all variations starting from currentNode (or from currentNode.parent if currentNode has no children)
            GameNode forkOrigin = !currentNode.children.isEmpty()
                ? currentNode
                : (currentNode.parent != null ? currentNode.parent : currentNode);

            if (forkOrigin.children.isEmpty()) {
                branchComboBox.addItem("Mainline (no sub-branches yet)");
                branchChoices.add(currentNode);
                branchComboBox.setSelectedIndex(0);
                branchComboBox.setEnabled(false);
                return;
            }

            branchComboBox.setEnabled(true);
            int selectedIdx = 0;
            int plyZero = forkOrigin.ply;
            String movePrefix = ((plyZero / 2) + 1) + (plyZero % 2 == 0 ? ". " : "... ");

            for (int i = 0; i < forkOrigin.children.size(); i++) {
                GameNode child = forkOrigin.children.get(i);
                String label = (i == 0 ? "Main: " : "Var " + i + ": ") + movePrefix + child.san;
                branchChoices.add(child);
                branchComboBox.addItem(label);
                if (child == currentNode || isAncestorOf(child, currentNode)) {
                    selectedIdx = i;
                }
            }
            branchComboBox.setSelectedIndex(selectedIdx);
        } finally {
            updatingBranchCombo = false;
        }
    }

    /**
     * Checks whether ancestor lies on the parent chain of node (or equals node).
     *
     * @param ancestor candidate ancestor node
     * @param node descendant node to test
     * @return true if node is at or below ancestor
     */
    private boolean isAncestorOf(GameNode ancestor, GameNode node) {
        GameNode walk = node;
        while (walk != null) {
            if (walk == ancestor) return true;
            walk = walk.parent;
        }
        return false;
    }

    /**
     * Updates the ply indicator text and enabled state of Analysis Mode replay buttons.
     */
    private void updateReplayControls() {
        if (mode != Mode.ANALYSIS) return;

        int total = getActiveBranchTotalPlies();
        int fullMove = (viewPly + 1) / 2;
        String stageText;
        if (viewPly == 0) {
            stageText = "Start (0 / " + total + " plies)";
        } else if (isViewingHistory()) {
            stageText = "Reviewing Move " + fullMove + " (" + viewPly + " / " + total + " plies)";
        } else {
            stageText = "Branch End Move " + fullMove + " (" + total + " / " + total + " plies)";
        }

        ChessBoard activeRefBoard = (mode == Mode.ANALYSIS) ? activeBranchBoard : liveBoard;
        String nowResult = displayedBoard.getLiveBoardResultToken();
        String base = "Now: " + nowResult + " | " + stageText;
        if (activeRefBoard.hasUploadedPgnResult()) {
            plyIndicatorLabel.setText("PGN: " + activeRefBoard.getUploadedPgnResult() + " | " + base);
        } else {
            plyIndicatorLabel.setText(base);
        }

        firstMoveButton.setEnabled(viewPly > 0);
        prevMoveButton.setEnabled(viewPly > 0);
        nextMoveButton.setEnabled(viewPly < total);
        lastMoveButton.setEnabled(viewPly < total);
        playToggleButton.setEnabled(total > 0);
    }

    /**
     * Prompts the player in Game Mode to claim a draw when threefold repetition or the 50-move rule applies.
     */
    private void checkClaimableDraws() {
        int currentCount = liveBoard.getCurrentPositionCount();
        // Allow re-prompting only after another full repetition cycle if the user declined earlier.
        if (currentCount >= 3 && (!threefoldPromptDeclined || currentCount >= lastDeclinedThreefoldCount + 3)) {
            int choice = JOptionPane.showConfirmDialog(
                this,
                "This position has occurred " + currentCount + " times (Threefold Repetition).\nWould you like to claim a draw?",
                "Threefold Repetition - Claim Draw?",
                JOptionPane.YES_NO_OPTION,
                JOptionPane.QUESTION_MESSAGE
            );
            if (choice == JOptionPane.YES_OPTION) {
                finishAsDraw("threefold repetition");
                return;
            }
            threefoldPromptDeclined = true;
            lastDeclinedThreefoldCount = currentCount;
        }

        int currentClock = liveBoard.getHalfMoveClock();
        if (currentClock >= 100 && (!fiftyMovePromptDeclined || currentClock >= lastDeclinedFiftyMoveClock + 100)) {
            int choice = JOptionPane.showConfirmDialog(
                this,
                (currentClock / 2) + " moves have been made with no pawn move or capture (50-Move Rule).\nWould you like to claim a draw?",
                "50-Move Rule - Claim Draw?",
                JOptionPane.YES_NO_OPTION,
                JOptionPane.QUESTION_MESSAGE
            );
            if (choice == JOptionPane.YES_OPTION) {
                finishAsDraw("the 50-move rule");
            } else {
                fiftyMovePromptDeclined = true;
                lastDeclinedFiftyMoveClock = currentClock;
            }
        }
    }

    /**
     * Records a draw on liveBoard, updates UI state, and displays the draw dialog.
     *
     * @param reason human-readable draw reason (e.g., mutual agreement, threefold repetition)
     */
    private void finishAsDraw(String reason) {
        liveBoard.claimDraw(reason);
        viewPly = liveBoard.getTotalMoves();
        displayedBoard = liveBoard;
        gameOver = true;
        gameOverPromptShown = true;
        updateMoveHistoryView();
        refreshStatus();
        updateReplayControls();
        repaint();

        String message = "Game Over: Draw by " + reason + ".\nFIDE Score (White - Black): "
            + liveBoard.getFormattedFideScore();
        Object[] options = {"New Game", "Exit"};
        int choice = JOptionPane.showOptionDialog(
            this, message, "Draw",
            JOptionPane.DEFAULT_OPTION, JOptionPane.INFORMATION_MESSAGE,
            null, options, options[0]
        );

        if (choice == 0) onNewGame.run();
        else if (choice == 1) returnToLauncher.run();
    }

    /**
     * Displays the game-over dialog once when a live game ends naturally (checkmate, stalemate, or insufficient material).
     */
    private void checkGameOverDialogIfNeeded() {
        if (!gameOver || gameOverPromptShown) return;
        gameOverPromptShown = true;

        String summary = liveBoard.getGameStatus() + "\nFIDE Score (White - Black): "
            + liveBoard.getFormattedFideScore();
        Object[] options = {"New Game", "Exit"};
        int choice = JOptionPane.showOptionDialog(
            this, summary, "Game Over",
            JOptionPane.DEFAULT_OPTION, JOptionPane.INFORMATION_MESSAGE,
            null, options, options[0]
        );

        if (choice == 0) onNewGame.run();
        else if (choice == 1) returnToLauncher.run();
    }

    /**
     * Finds a legal move in currentLegalMoves targeting (targetRow, targetCol).
     *
     * @param targetRow destination row index
     * @param targetCol destination column index
     * @return matching legal Move, or null if none matches
     */
    private Move findMatchingMove(int targetRow, int targetCol) {
        for (Move m : currentLegalMoves) {
            if (m.sameDestination(targetRow, targetCol)) return m;
        }
        return null;
    }

    /**
     * Prompts the user to choose a promotion piece when a move has a non-null promotionType.
     *
     * @param m candidate move that may promote a pawn
     * @return move with the user's chosen promotion piece, or m unchanged if not a promotion
     */
    private Move promptPromotionIfNeeded(Move m) {
        if (m.promotionType == null) return m;

        String[] options = {"Queen", "Rook", "Bishop", "Knight"};
        int choice = JOptionPane.showOptionDialog(
            this,
            "Choose a piece for pawn promotion:",
            "Pawn Promotion",
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.PLAIN_MESSAGE,
            null,
            options,
            options[0]
        );

        Piece.Type selectedType = switch (choice) {
            case 1 -> Piece.Type.ROOK;
            case 2 -> Piece.Type.BISHOP;
            case 3 -> Piece.Type.KNIGHT;
            default -> Piece.Type.QUEEN;
        };

        return new Move(m.fromRow, m.fromCol, m.toRow, m.toCol, false, false, selectedType);
    }

    /**
     * Clears the currently selected square and its legal-move highlights.
     */
    private void clearSelection() {
        selectedRow = -1;
        selectedCol = -1;
        currentLegalMoves = Collections.emptyList();
    }

    /**
     * Formats a prefix showing the result tag from an uploaded PGN in Analysis Mode, if present.
     *
     * @return formatted PGN result prefix, or an empty string if not applicable
     */
    private String formatUploadedResultPrefix() {
        if (mode != Mode.ANALYSIS || !activeBranchBoard.hasUploadedPgnResult()) return "";
        return "PGN Result: " + activeBranchBoard.getUploadedPgnResult() + " | ";
    }

    /**
     * Builds the trailing status segment showing live result token and FIDE score.
     *
     * @return formatted result and FIDE score suffix
     */
    private String buildStatusSuffix() {
        ChessBoard scoreBoard = (mode == Mode.ANALYSIS) ? activeBranchBoard : liveBoard;
        return "Live Result: " + displayedBoard.getLiveBoardResultToken()
            + " | Score (W-B): " + scoreBoard.getFormattedFideScore();
    }

    /**
     * Updates statusLabel and synchronizes gameOver state for the live board.
     */
    public void refreshStatus() {
        String status = displayedBoard.getGameStatus();
        if (mode == Mode.ANALYSIS) {
            String pgnPrefix = formatUploadedResultPrefix();
            int totalPlies = getActiveBranchTotalPlies();
            if (isViewingHistory()) {
                statusLabel.setText(pgnPrefix + "Branch View (" + viewPly + "/"
                    + totalPlies + ") - " + status + " | " + buildStatusSuffix());
            } else {
                statusLabel.setText(pgnPrefix + status + " | " + buildStatusSuffix());
            }
        } else {
            statusLabel.setText(status + " | Score (W-B): " + liveBoard.getFormattedFideScore());
        }

        boolean sideToMove = liveBoard.whiteToMove;
        boolean inCheck = liveBoard.isKingInCheck(sideToMove);
        boolean hasMoves = liveBoard.hasAnyLegalMove(sideToMove);
        boolean actualBoardEnd = (!hasMoves && inCheck)
            || !hasMoves
            || liveBoard.isInsufficientMaterial()
            || liveBoard.isResigned()
            || liveBoard.getGameStatus().startsWith("Draw by ");

        gameOver = actualBoardEnd;
        // Allow the game-over dialog to appear again if the board is reset to an active game.
        if (!actualBoardEnd) gameOverPromptShown = false;
    }

    /**
     * Resets boards, analysis variation tree, clocks, selection, and UI state back to the starting position.
     */
    public void resetGame() {
        stopAutoPlay();
        liveBoard.setupBoard();
        analysisRoot = new GameNode(null, null, null, 0);
        currentNode = analysisRoot;
        activeBranchBoard = new ChessBoard();
        displayedBoard = (mode == Mode.ANALYSIS) ? activeBranchBoard : liveBoard;
        viewPly = 0;
        gameOver = false;
        gameOverPromptShown = false;
        resetDrawPromptState();
        clearSelection();
        updateMoveHistoryView();
        refreshStatus();
        updateReplayControls();
        repaint();
    }

    /**
     * Custom Swing canvas that scales the 8x8 chessboard, handles square clicks, and renders
     * squares, selection highlights, legal-move indicators, and Unicode chess pieces.
     *
     * <p>Nested as a private inner class so it can directly read ChessPanel's mode,
     * flip state, selection coordinates, legal moves, and displayedBoard.</p>
     */
    private class BoardCanvas extends JPanel {

        /** Serialization version UID for Swing JPanel compatibility. */
        private static final long serialVersionUID = 1L;

        /**
         * Initializes canvas background, preferred size, and mouse press handling for square selection/moves.
         */
        BoardCanvas() {
            setBackground(new Color(45, 45, 48));
            setPreferredSize(new Dimension(DEFAULT_TILE_SIZE * ChessBoard.SIZE, DEFAULT_TILE_SIZE * ChessBoard.SIZE));
            addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    if (mode == Mode.GAME && gameOver) return;

                    BoardMetrics metrics = computeBoardMetrics();
                    int viewCol = (e.getX() - metrics.offsetX) / metrics.tileSize;
                    int viewRow = (e.getY() - metrics.offsetY) / metrics.tileSize;
                    if (!displayedBoard.inBounds(viewRow, viewCol)) return;

                    // Convert visual (flipped) coordinates back to logical board indices (0 = rank 8, 7 = rank 1).
                    int row = boardFlipped ? (ChessBoard.SIZE - 1 - viewRow) : viewRow;
                    int col = boardFlipped ? (ChessBoard.SIZE - 1 - viewCol) : viewCol;
                    handleSquareClick(row, col);
                }
            });
        }

        /**
         * Computes square tile size and centering offsets to fit a square board inside the panel.
         *
         * <p>Using Math.min(availableW, availableH) keeps every square 1:1 proportional
         * regardless of window aspect ratio.</p>
         *
         * @return BoardMetrics holding tile size and top-left centering offsets
         */
        private BoardMetrics computeBoardMetrics() {
            int availableW = Math.max(1, getWidth());
            int availableH = Math.max(1, getHeight());
            int boardSpan = Math.min(availableW, availableH);
            int tileSize = Math.max(MIN_TILE_SIZE, boardSpan / ChessBoard.SIZE);
            int totalBoardSize = tileSize * ChessBoard.SIZE;
            int offsetX = (availableW - totalBoardSize) / 2;
            int offsetY = (availableH - totalBoardSize) / 2;
            return new BoardMetrics(tileSize, offsetX, offsetY);
        }

        /**
         * Paints the 8x8 board squares, selected square highlight, legal-move dots, and pieces.
         *
         * @param g Swing Graphics context provided by the paint subsystem
         */
        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g;
            // Enable anti-aliasing so legal-move circles and Unicode chess glyphs render smoothly.
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            BoardMetrics metrics = computeBoardMetrics();
            int tileSize = metrics.tileSize;
            int ox = metrics.offsetX;
            int oy = metrics.offsetY;

            // Use a green/cream palette in Analysis Mode to visually distinguish review from live play.
            Color lightSquare = (mode == Mode.ANALYSIS)
                ? new Color(238, 238, 210)
                : new Color(240, 217, 181);
            Color darkSquare = (mode == Mode.ANALYSIS)
                ? new Color(118, 150, 86)
                : new Color(181, 136, 99);
            Color highlightSquare = new Color(246, 246, 105, 170);

            for (int r = 0; r < ChessBoard.SIZE; r++) {
                for (int c = 0; c < ChessBoard.SIZE; c++) {
                    int vr = boardFlipped ? (ChessBoard.SIZE - 1 - r) : r;
                    int vc = boardFlipped ? (ChessBoard.SIZE - 1 - c) : c;
                    int x = ox + vc * tileSize;
                    int y = oy + vr * tileSize;
                    boolean isLight = (r + c) % 2 == 0;
                    g2.setColor(isLight ? lightSquare : darkSquare);
                    g2.fillRect(x, y, tileSize, tileSize);

                    if (r == selectedRow && c == selectedCol) {
                        g2.setColor(highlightSquare);
                        g2.fillRect(x, y, tileSize, tileSize);
                    }
                }
            }

            g2.setColor(new Color(40, 40, 40, 110));
            for (Move m : currentLegalMoves) {
                int vr = boardFlipped ? (ChessBoard.SIZE - 1 - m.toRow) : m.toRow;
                int vc = boardFlipped ? (ChessBoard.SIZE - 1 - m.toCol) : m.toCol;
                int cx = ox + vc * tileSize + tileSize / 2;
                int cy = oy + vr * tileSize + tileSize / 2;
                int radius = Math.max(4, tileSize / 5);
                g2.fillOval(cx - radius, cy - radius, radius * 2, radius * 2);
            }

            int fontSize = Math.max(18, (int) (tileSize * 0.72));
            g2.setFont(new Font("Serif", Font.PLAIN, fontSize));
            FontMetrics fm = g2.getFontMetrics();
            for (int r = 0; r < ChessBoard.SIZE; r++) {
                for (int c = 0; c < ChessBoard.SIZE; c++) {
                    Piece p = displayedBoard.getPiece(r, c);
                    if (p == null) continue;

                    int vr = boardFlipped ? (ChessBoard.SIZE - 1 - r) : r;
                    int vc = boardFlipped ? (ChessBoard.SIZE - 1 - c) : c;
                    String sym = p.getSymbol();
                    int x = ox + vc * tileSize + (tileSize - fm.stringWidth(sym)) / 2;
                    int y = oy + vr * tileSize + ((tileSize - fm.getHeight()) / 2) + fm.getAscent();

                    if (p.isWhite) {
                        // Draw a subtle dark drop shadow behind White pieces so light glyphs stay readable on light squares.
                        g2.setColor(new Color(30, 30, 30, 180));
                        g2.drawString(sym, x + 1, y + 1);
                        g2.setColor(Color.WHITE);
                    } else {
                        g2.setColor(Color.BLACK);
                    }
                    g2.drawString(sym, x, y);
                }
            }
        }

        /**
         * Immutable layout measurements for rendering the centered square chessboard.
         *
         * @param tileSize pixel width and height of each square
         * @param offsetX horizontal pixel offset from the left edge of BoardCanvas
         * @param offsetY vertical pixel offset from the top edge of BoardCanvas
         */
        private record BoardMetrics(int tileSize, int offsetX, int offsetY) { }
    }
}