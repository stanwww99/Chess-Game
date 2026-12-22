import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.List;

/**
 * Swing UI panel for a FIDE-style chess game.
 *
 * Responsibilities:
 * - Renders a dynamically scaled 8x8 board, pieces, selection highlights, and legal-move dots
 * - Handles piece selection, move execution, pawn promotions, draw offers, and FIDE draw claims
 * - Supports stepping through move history (ply-by-ply or auto-play) without mutating live game state
 * - Displays PGN move history and exports games to .pgn files
 *
 * @author Stanley Weng
 * @date Dec 21 2026
 */
public class ChessPanel extends JPanel {

    private static final long serialVersionUID = 1L;

    // Minimum square size keeps pieces and clicks usable even if the window is shrunk small.
    private static final int MIN_TILE_SIZE = 36;
    private static final int DEFAULT_TILE_SIZE = 76;

    // liveBoard holds the actual ongoing game; displayedBoard points to a snapshot when reviewing history.
    private final ChessBoard liveBoard = new ChessBoard();
    private ChessBoard displayedBoard = liveBoard;

    // 0 = starting position before move 1; liveBoard.getTotalMoves() = latest live position.
    private int viewPly = 0;

    private final JLabel statusLabel;
    private final JTextArea moveHistoryArea;
    private final JLabel plyIndicatorLabel;

    private final JButton firstMoveButton;
    private final JButton prevMoveButton;
    private final JButton nextMoveButton;
    private final JButton lastMoveButton;
    private final JButton playToggleButton;
    private final JButton exportPgnButton;

    // Swing Timer runs on the Event Dispatch Thread (EDT), so UI updates inside it are thread-safe.
    private final Timer autoPlayTimer;

    // Tracks which square is currently selected (-1 means nothing selected) and its legal moves.
    private int selectedRow = -1;
    private int selectedCol = -1;
    private List<Move> currentLegalMoves = Collections.emptyList();

    // gameOverPromptShown prevents popping up the same end-of-game modal repeatedly.
    private boolean gameOver = false;
    private boolean gameOverPromptShown = false;

    // Track whether the player declined a draw claim so we don't spam the same popup every move,
    // while still re-prompting if another full repetition cycle or another 100 half-moves happens.
    private boolean threefoldPromptDeclined = false;
    private boolean fiftyMovePromptDeclined = false;
    private int lastDeclinedThreefoldCount = 0;
    private int lastDeclinedFiftyMoveClock = 0;

    // Callbacks wired by the parent frame/app so ChessPanel stays decoupled from navigation and PGN state.
    private Runnable returnToLauncher = () -> { };
    private Runnable onNewGame = this::resetGame;

    /**
     * Builds the board canvas, PGN history sidebar, replay controls, and export button.
     *
     * @param statusLabel shared status bar label showing turn, check/game state, and FIDE score
     */
    @SuppressWarnings("unused")
    public ChessPanel(JLabel statusLabel) {
        this.statusLabel = statusLabel;
        setLayout(new BorderLayout());

        // Main 8x8 board sits in the center so it can grow and shrink with the window.
        BoardCanvas boardCanvas = new BoardCanvas();
        add(boardCanvas, BorderLayout.CENTER);

        // Read-only monospace text area keeps SAN move columns aligned cleanly.
        moveHistoryArea = new JTextArea(18, 22);
        moveHistoryArea.setEditable(false);
        moveHistoryArea.setFont(new Font("Monospaced", Font.PLAIN, 13));
        moveHistoryArea.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));

        // Clicking a move token in the PGN history jumps straight to that ply for inspection.
        moveHistoryArea.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                int ply = plyIndexAtOffset(moveHistoryArea.viewToModel2D(e.getPoint()));
                if (ply > 0) {
                    stopAutoPlay();
                    goToPly(ply);
                }
            }
        });

        plyIndicatorLabel = new JLabel("Start (Ply 0 / 0)", SwingConstants.CENTER);
        plyIndicatorLabel.setFont(new Font("SansSerif", Font.BOLD, 12));
        plyIndicatorLabel.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));

        firstMoveButton = new JButton("|<");
        prevMoveButton = new JButton("<");
        nextMoveButton = new JButton(">");
        lastMoveButton = new JButton(">|");
        playToggleButton = new JButton("Play");
        exportPgnButton = new JButton("Save PGN");

        firstMoveButton.setToolTipText("Jump to the start of the game");
        prevMoveButton.setToolTipText("Step back one move");
        nextMoveButton.setToolTipText("Step forward one move");
        lastMoveButton.setToolTipText("Jump to the latest move");
        playToggleButton.setToolTipText("Play or pause automatic move replay");
        exportPgnButton.setToolTipText("Export the game to a .pgn file");

        firstMoveButton.addActionListener(e -> goToPly(0));
        prevMoveButton.addActionListener(e -> goToPly(viewPly - 1));
        nextMoveButton.addActionListener(e -> goToPly(viewPly + 1));
        lastMoveButton.addActionListener(e -> goToPly(liveBoard.getTotalMoves()));
        playToggleButton.addActionListener(e -> toggleAutoPlay());
        exportPgnButton.addActionListener(e -> exportPgnFile());

        // Step forward every 650 ms during auto-play; stop automatically once we hit the end.
        autoPlayTimer = new Timer(650, e -> {
            if (viewPly < liveBoard.getTotalMoves()) {
                goToPly(viewPly + 1);
            } else {
                stopAutoPlay();
            }
        });

        // Group step/play buttons in the middle row and place Save PGN right underneath.
        JPanel navRow = new JPanel(new FlowLayout(FlowLayout.CENTER, 4, 2));
        navRow.add(firstMoveButton);
        navRow.add(prevMoveButton);
        navRow.add(playToggleButton);
        navRow.add(nextMoveButton);
        navRow.add(lastMoveButton);

        JPanel exportRow = new JPanel(new FlowLayout(FlowLayout.CENTER, 4, 2));
        exportRow.add(exportPgnButton);

        JPanel replayControls = new JPanel(new BorderLayout());
        replayControls.add(plyIndicatorLabel, BorderLayout.NORTH);
        replayControls.add(navRow, BorderLayout.CENTER);
        replayControls.add(exportRow, BorderLayout.SOUTH);

        // Sidebar holds the scrollable move list above the replay and export controls.
        JPanel historyPanel = new JPanel(new BorderLayout());
        historyPanel.setBorder(BorderFactory.createTitledBorder("PGN Move History"));
        historyPanel.add(new JScrollPane(moveHistoryArea), BorderLayout.CENTER);
        historyPanel.add(replayControls, BorderLayout.SOUTH);
        add(historyPanel, BorderLayout.EAST);

        updateMoveHistoryView();
        updateStatus();
        updateReplayControls();
    }

    /**
     * Converts a character offset inside the PGN move history text area into a 1-based ply number.
     *
     * Scans token-by-token so we count actual moves (both White and Black half-moves) and ignore
     * move numbers like "1." or game result markers like "1-0" and "1/2-1/2".
     *
     * @param offset character index in moveHistoryArea where the user clicked
     * @return 1-based ply index if clicked on a move token, or -1 if on whitespace/non-move text
     */
    private int plyIndexAtOffset(int offset) {
        String text = moveHistoryArea.getText();
        if (text == null || text.isEmpty() || offset < 0 || offset >= text.length()) {
            return -1;
        }

        int totalPlies = liveBoard.getTotalMoves();
        int ply = 0;
        int i = 0;
        int n = text.length();

        while (i < n && ply < totalPlies) {
            while (i < n && Character.isWhitespace(text.charAt(i))) {
                i++;
            }
            if (i >= n) break;

            int start = i;
            while (i < n && !Character.isWhitespace(text.charAt(i))) {
                i++;
            }
            String token = text.substring(start, i);

            // Skip move numbers (e.g., "1.", "12...") and PGN termination/result tokens.
            if (token.matches("\\d+\\.+") || "1-0".equals(token) || "0-1".equals(token)
                || "1/2-1/2".equals(token) || "*".equals(token)) {
                continue;
            }

            ply++;
            if (offset >= start && offset < i) {
                return ply;
            }
        }
        return -1;
    }

    /**
     * Returns the total number of half-moves (plies) played so far on the live board.
     *
     * @return recorded ply count on liveBoard
     */
    public int getLiveTotalMoves() {
        return liveBoard.getTotalMoves();
    }

    /**
     * Clears draw-claim decline tracking so a fresh or newly loaded game starts clean.
     */
    private void resetDrawPromptState() {
        threefoldPromptDeclined = false;
        fiftyMovePromptDeclined = false;
        lastDeclinedThreefoldCount = 0;
        lastDeclinedFiftyMoveClock = 0;
    }

    /**
     * Registers a callback for exiting back to the main launcher/menu screen.
     *
     * @param returnToLauncher runnable to invoke when Exit is selected in end-of-game dialogs
     */
    public void setReturnToLauncher(Runnable returnToLauncher) {
        this.returnToLauncher = (returnToLauncher != null) ? returnToLauncher : () -> { };
    }

    /**
     * Registers a callback for starting a new game (useful when outer UI tracks extra state).
     *
     * @param onNewGame runnable to invoke when New Game is selected in end-of-game dialogs
     */
    public void setOnNewGame(Runnable onNewGame) {
        this.onNewGame = (onNewGame != null) ? onNewGame : this::resetGame;
    }

    /**
     * Parses PGN text into the live board, jumps to the final loaded ply, and checks end state.
     *
     * @param pgnText raw PGN string containing moves (and optional headers)
     * @return result object summarizing loaded moves and any invalid SAN tokens encountered
     */
    public ChessBoard.PgnLoadResult loadPgnText(String pgnText) {
        stopAutoPlay();
        ChessBoard.PgnLoadResult result = liveBoard.loadPgnMoves(pgnText);

        // Jump straight to the end of the loaded game so the user sees the final position first.
        displayedBoard = liveBoard;
        viewPly = liveBoard.getTotalMoves();
        gameOverPromptShown = false;
        resetDrawPromptState();
        clearSelection();
        updateMoveHistoryView();
        updateStatus();
        updateReplayControls();
        repaint();
        checkGameOverDialogIfNeeded();
        return result;
    }

    /**
     * Prompts the user with a save dialog and writes the current game as a standard .pgn file.
     *
     * Automatically appends ".pgn" if omitted and asks before overwriting an existing file.
     */
    public void exportPgnFile() {
        stopAutoPlay();

        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Export Game as PGN");
        chooser.setFileFilter(new FileNameExtensionFilter("Portable Game Notation (*.pgn)", "pgn"));
        chooser.setSelectedFile(new File("chess-game.pgn"));

        int result = chooser.showSaveDialog(this);
        if (result != JFileChooser.APPROVE_OPTION) {
            return;
        }

        File targetFile = chooser.getSelectedFile();
        // Ensure files saved without an extension still get a .pgn suffix.
        if (!targetFile.getName().toLowerCase().endsWith(".pgn")) {
            targetFile = new File(targetFile.getParentFile(), targetFile.getName() + ".pgn");
        }

        // Confirm before overwriting so the user doesn't accidentally wipe an existing PGN file.
        if (targetFile.exists()) {
            int overwrite = JOptionPane.showConfirmDialog(
                this,
                "The file \"" + targetFile.getName() + "\" already exists.\nDo you want to replace it?",
                "Confirm Overwrite",
                JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE
            );
            if (overwrite != JOptionPane.YES_OPTION) {
                return;
            }
        }

        String dateString = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy.MM.dd"));
        String pgnContent = liveBoard.toPgnDocument(
            "FIDE Chess Game",
            "FIDE Chess App",
            dateString,
            "White",
            "Black"
        );

        try {
            Files.writeString(targetFile.toPath(), pgnContent, StandardCharsets.UTF_8);
            statusLabel.setText("Exported PGN to " + targetFile.getName() + " | Score (W-B): "
                + liveBoard.getFormattedFideScore());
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
     * Switches the view to a specific ply index, clamping out-of-range values safely.
     *
     * When viewing the latest ply, we reference liveBoard directly; for earlier plies, we
     * reconstruct a snapshot board so live game state stays untouched.
     *
     * @param targetPly desired ply index (0 to liveBoard.getTotalMoves())
     */
    public void goToPly(int targetPly) {
        int maxPly = liveBoard.getTotalMoves();
        int clamped = Math.max(0, Math.min(targetPly, maxPly));
        clearSelection();

        viewPly = clamped;
        if (viewPly == maxPly) {
            displayedBoard = liveBoard;
        } else {
            displayedBoard = liveBoard.boardAtPly(viewPly);
        }

        if (viewPly >= maxPly) {
            stopAutoPlay();
        }

        updateMoveHistoryView();
        updateStatus();
        updateReplayControls();
        repaint();
    }

    /**
     * Toggles automatic replay; if already at the end of the game, restarts playback from ply 0.
     */
    private void toggleAutoPlay() {
        if (autoPlayTimer.isRunning()) {
            stopAutoPlay();
        } else {
            if (liveBoard.getTotalMoves() == 0) return;
            // Restart from the opening position if the user hits Play while already at the latest move.
            if (viewPly >= liveBoard.getTotalMoves()) {
                goToPly(0);
            }
            playToggleButton.setText("Pause");
            autoPlayTimer.start();
        }
    }

    /**
     * Stops auto-play if running and resets the toggle button label to "Play".
     */
    private void stopAutoPlay() {
        if (autoPlayTimer.isRunning()) {
            autoPlayTimer.stop();
        }
        playToggleButton.setText("Play");
    }

    /**
     * Checks whether the UI is currently showing a historical snapshot rather than the live move.
     *
     * @return true if viewPly is behind the latest recorded move
     */
    private boolean isViewingHistory() {
        return viewPly < liveBoard.getTotalMoves();
    }

    /**
     * Handles a draw offer from the active player and prompts the opponent to accept or decline.
     *
     * Disabled while the game is already over or while stepping through past moves.
     */
    public void proposeDraw() {
        if (gameOver || isViewingHistory()) return;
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
                + " | Score (W-B): " + liveBoard.getFormattedFideScore());
        }
    }

    /**
     * Processes a click on a board square: executes a legal move to that square if a piece is
     * already selected, or selects a friendly piece to display its legal moves.
     *
     * @param row clicked board row (0..SIZE-1)
     * @param col clicked board column (0..SIZE-1)
     */
    private void handleSquareClick(int row, int col) {
        // Prevent making live moves while inspecting an earlier ply.
        if (isViewingHistory()) return;
        stopAutoPlay();

        // If a piece is already selected, see if the clicked square is one of its legal destinations.
        if (selectedRow != -1) {
            Move chosen = findMatchingMove(row, col);
            if (chosen != null) {
                Move finalMove = promptPromotionIfNeeded(chosen);
                liveBoard.makeMove(finalMove);
                viewPly = liveBoard.getTotalMoves();
                displayedBoard = liveBoard;

                clearSelection();
                updateMoveHistoryView();
                updateStatus();
                updateReplayControls();
                repaint();

                // Check claimable draws first so a claimed draw ends cleanly without extra prompts.
                if (!gameOver) {
                    checkClaimableDraws();
                }
                checkGameOverDialogIfNeeded();
                return;
            }
        }

        // Otherwise, select a piece belonging to the side whose turn it is (or deselect on empty/enemy click).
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
     * Syncs the PGN text area with liveBoard and auto-scrolls to the bottom.
     */
    private void updateMoveHistoryView() {
        moveHistoryArea.setText(liveBoard.getPgnMoveText());
        moveHistoryArea.setCaretPosition(moveHistoryArea.getDocument().getLength());
    }

    /**
     * Updates the ply status label and enables/disables replay buttons based on current viewPly.
     */
    private void updateReplayControls() {
        int total = liveBoard.getTotalMoves();
        int fullMove = (viewPly + 1) / 2;
        if (viewPly == 0) {
            plyIndicatorLabel.setText("Start (0 / " + total + " plies)");
        } else if (isViewingHistory()) {
            plyIndicatorLabel.setText("Reviewing Move " + fullMove + " (" + viewPly + " / " + total + " plies)");
        } else {
            plyIndicatorLabel.setText("Live Move " + fullMove + " (" + total + " / " + total + " plies)");
        }

        // Disable backward/forward buttons when already at either end of the move list.
        firstMoveButton.setEnabled(viewPly > 0);
        prevMoveButton.setEnabled(viewPly > 0);
        nextMoveButton.setEnabled(viewPly < total);
        lastMoveButton.setEnabled(viewPly < total);
        playToggleButton.setEnabled(total > 0);
    }

    /**
     * Checks FIDE claimable draw conditions (threefold repetition and 50-move rule).
     *
     * Note: The half-move clock counts half-moves (plies), so 100 half-moves equals 50 full moves
     * without a pawn advance or capture.
     */
    private void checkClaimableDraws() {
        int currentCount = liveBoard.getCurrentPositionCount();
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
            // Remember the count when declined so we don't pop up on every single move afterward.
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
     * Finalizes the live game as a draw, updates all UI state, and shows the end-of-game dialog.
     *
     * @param reason description of how the draw occurred (e.g., "mutual agreement")
     */
    private void finishAsDraw(String reason) {
        liveBoard.claimDraw(reason);
        viewPly = liveBoard.getTotalMoves();
        displayedBoard = liveBoard;
        gameOver = true;
        gameOverPromptShown = true;
        updateMoveHistoryView();
        updateStatus();
        updateReplayControls();
        repaint();

        String message = "Game Over: Draw by " + reason + ".\nFIDE Score (White - Black): "
            + liveBoard.getFormattedFideScore();
        Object[] options = {"New Game", "Exit"};
        int choice = JOptionPane.showOptionDialog(
            this,
            message,
            "Draw",
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.INFORMATION_MESSAGE,
            null,
            options,
            options[0]
        );

        if (choice == 0) {
            onNewGame.run();
        } else if (choice == 1) {
            returnToLauncher.run();
        }
    }

    /**
     * Displays the game-over dialog once when the live game ends and the user isn't viewing history.
     */
    private void checkGameOverDialogIfNeeded() {
        // Avoid popping up over a historical board view or showing the same dialog twice.
        if (!gameOver || gameOverPromptShown || isViewingHistory()) {
            return;
        }
        gameOverPromptShown = true;

        String summary = liveBoard.getGameStatus() + "\nFIDE Score (White - Black): "
            + liveBoard.getFormattedFideScore();
        Object[] options = {"New Game", "Exit"};
        int choice = JOptionPane.showOptionDialog(
            this,
            summary,
            "Game Over",
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.INFORMATION_MESSAGE,
            null,
            options,
            options[0]
        );

        if (choice == 0) {
            onNewGame.run();
        } else if (choice == 1) {
            returnToLauncher.run();
        }
    }

    /**
     * Finds a move in currentLegalMoves whose destination matches (targetRow, targetCol).
     *
     * @param targetRow destination row index
     * @param targetCol destination column index
     * @return matching legal Move, or null if none exists
     */
    private Move findMatchingMove(int targetRow, int targetCol) {
        for (Move m : currentLegalMoves) {
            if (m.sameDestination(targetRow, targetCol)) {
                return m;
            }
        }
        return null;
    }

    /**
     * Prompts the user to pick a promotion piece when a move has a non-null promotionType.
     *
     * Defaults to Queen if the dialog is closed or dismissed without picking an option.
     *
     * @param m candidate move being played
     * @return move with the chosen promotion piece type, or m unchanged if not a promotion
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

        // Fall back to a Queen if the user closes the dialog without choosing.
        Piece.Type selectedType = switch (choice) {
            case 1 -> Piece.Type.ROOK;
            case 2 -> Piece.Type.BISHOP;
            case 3 -> Piece.Type.KNIGHT;
            default -> Piece.Type.QUEEN;
        };

        return new Move(m.fromRow, m.fromCol, m.toRow, m.toCol, false, false, selectedType);
    }

    /**
     * Resets piece selection and clears legal-move hint markers.
     */
    private void clearSelection() {
        selectedRow = -1;
        selectedCol = -1;
        currentLegalMoves = Collections.emptyList();
    }

    /**
     * Refreshes the top status label and updates the local gameOver flag from liveBoard's status.
     */
    private void updateStatus() {
        String status = displayedBoard.getGameStatus();
        String scoreText = "Score (W-B): " + liveBoard.getFormattedFideScore();
        if (isViewingHistory()) {
            statusLabel.setText("History View (" + viewPly + "/" + liveBoard.getTotalMoves() + ") - "
                + status + " | " + scoreText);
        } else {
            statusLabel.setText(status + " | " + scoreText);
        }
        gameOver = liveBoard.getGameStatus().contains("checkmate")
            || liveBoard.getGameStatus().contains("stalemate")
            || liveBoard.getGameStatus().startsWith("Draw by ");
    }

    /**
     * Resets the live board, view state, prompts, and UI back to a brand-new game at ply 0.
     */
    public void resetGame() {
        stopAutoPlay();
        liveBoard.setupBoard();
        displayedBoard = liveBoard;
        viewPly = 0;
        gameOver = false;
        gameOverPromptShown = false;
        resetDrawPromptState();
        clearSelection();
        updateMoveHistoryView();
        updateStatus();
        updateReplayControls();
        repaint();
    }

    /**
     * Custom drawing surface that renders an 8x8 square chessboard centered inside its bounds.
     */
    private class BoardCanvas extends JPanel {

        private static final long serialVersionUID = 1L;

        /**
         * Initializes canvas colors/size and attaches mouse press handling for board clicks.
         */
        BoardCanvas() {
            setBackground(new Color(45, 45, 48));
            setPreferredSize(new Dimension(DEFAULT_TILE_SIZE * ChessBoard.SIZE, DEFAULT_TILE_SIZE * ChessBoard.SIZE));
            addMouseListener(new MouseAdapter() {
                /**
                 * Converts pixel coordinates into (row, col) grid indices and delegates to handleSquareClick.
                 *
                 * Ignores clicks if the game has ended or if the user is viewing past moves.
                 *
                 * @param e mouse press event in canvas coordinates
                 */
                @Override
                public void mousePressed(MouseEvent e) {
                    if (gameOver || isViewingHistory()) return;

                    BoardMetrics metrics = computeBoardMetrics();
                    int col = (e.getX() - metrics.offsetX) / metrics.tileSize;
                    int row = (e.getY() - metrics.offsetY) / metrics.tileSize;
                    if (!displayedBoard.inBounds(row, col)) return;

                    handleSquareClick(row, col);
                }
            });
        }

        /**
         * Calculates square tile size and centering offsets so the board stays square when resized.
         *
         * @return metrics containing tileSize, offsetX, and offsetY
         */
        private BoardMetrics computeBoardMetrics() {
            int availableW = Math.max(1, getWidth());
            int availableH = Math.max(1, getHeight());
            // Use the smaller dimension so the 8x8 grid stays square and centered in non-square panels.
            int boardSpan = Math.min(availableW, availableH);
            int tileSize = Math.max(MIN_TILE_SIZE, boardSpan / ChessBoard.SIZE);
            int totalBoardSize = tileSize * ChessBoard.SIZE;
            int offsetX = (availableW - totalBoardSize) / 2;
            int offsetY = (availableH - totalBoardSize) / 2;
            return new BoardMetrics(tileSize, offsetX, offsetY);
        }

        /**
         * Paints the squares, selected-piece highlight, legal-move dots, and Unicode chess pieces.
         *
         * @param g graphics context provided by Swing
         */
        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g;
            // Smooth edges on legal-move circles and Unicode piece glyphs across window sizes.
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            BoardMetrics metrics = computeBoardMetrics();
            int tileSize = metrics.tileSize;
            int ox = metrics.offsetX;
            int oy = metrics.offsetY;

            Color lightSquare = new Color(240, 217, 181);
            Color darkSquare = new Color(181, 136, 99);
            Color highlightSquare = new Color(246, 246, 105, 170);

            // 1. Draw the 8x8 checkerboard squares and highlight the currently selected square.
            for (int r = 0; r < ChessBoard.SIZE; r++) {
                for (int c = 0; c < ChessBoard.SIZE; c++) {
                    int x = ox + c * tileSize;
                    int y = oy + r * tileSize;
                    boolean isLight = (r + c) % 2 == 0;
                    g2.setColor(isLight ? lightSquare : darkSquare);
                    g2.fillRect(x, y, tileSize, tileSize);

                    if (r == selectedRow && c == selectedCol) {
                        g2.setColor(highlightSquare);
                        g2.fillRect(x, y, tileSize, tileSize);
                    }
                }
            }

            // 2. Draw subtle circular hints on destination squares for all legal moves of the selected piece.
            g2.setColor(new Color(40, 40, 40, 110));
            for (Move m : currentLegalMoves) {
                int cx = ox + m.toCol * tileSize + tileSize / 2;
                int cy = oy + m.toRow * tileSize + tileSize / 2;
                int radius = Math.max(4, tileSize / 5);
                g2.fillOval(cx - radius, cy - radius, radius * 2, radius * 2);
            }

            // 3. Draw piece glyphs scaled relative to tileSize and centered inside each square.
            int fontSize = Math.max(18, (int) (tileSize * 0.72));
            g2.setFont(new Font("Serif", Font.PLAIN, fontSize));
            FontMetrics fm = g2.getFontMetrics();
            for (int r = 0; r < ChessBoard.SIZE; r++) {
                for (int c = 0; c < ChessBoard.SIZE; c++) {
                    Piece p = displayedBoard.getPiece(r, c);
                    if (p == null) continue;

                    String sym = p.getSymbol();
                    int x = ox + c * tileSize + (tileSize - fm.stringWidth(sym)) / 2;
                    int y = oy + r * tileSize + ((tileSize - fm.getHeight()) / 2) + fm.getAscent();

                    // Add a subtle dark drop shadow on White glyphs so they remain readable on light squares.
                    if (p.isWhite) {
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
         * Immutable snapshot of board layout measurements for a single paint/click pass.
         */
        private record BoardMetrics(int tileSize, int offsetX, int offsetY) { }
    }
}