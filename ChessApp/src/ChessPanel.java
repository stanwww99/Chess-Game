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
import java.util.Collections;
import java.util.List;

/**
 * Swing UI panel for an independent chess mode, supporting either live gameplay
 * or move-by-move analysis, variation branching, and PGN import and export.
 *
 * @author Stanley Weng
 * @date Dec 21 2026
 */
public class ChessPanel extends JPanel {

    /**
     * Identifies whether the panel operates as a live game board or an analysis board.
     */
    public enum Mode {
        GAME,
        ANALYSIS
    }

    private static final long serialVersionUID = 1L;

    private static final int MIN_TILE_SIZE = 36;
    private static final int DEFAULT_TILE_SIZE = 76;

    private final Mode mode;
    // Keep liveBoard as the authoritative game record while displayedBoard can point to a
    // temporary snapshot board when stepping through earlier plies in Analysis Mode.
    private final ChessBoard liveBoard = new ChessBoard();
    private ChessBoard displayedBoard = liveBoard;

    private boolean boardFlipped = false;
    private int viewPly = 0;

    private final JLabel statusLabel;
    private final JTextArea moveHistoryArea;
    private final JLabel plyIndicatorLabel;

    private final JButton firstMoveButton;
    private final JButton prevMoveButton;
    private final JButton nextMoveButton;
    private final JButton lastMoveButton;
    private final JButton playToggleButton;
    private final JButton flipBoardButton;
    private final JButton uploadPgnButton;
    private final JButton clearPgnButton;
    private final JButton exportPgnButton;

    private final Timer autoPlayTimer;

    private int selectedRow = -1;
    private int selectedCol = -1;
    private List<Move> currentLegalMoves = Collections.emptyList();

    private boolean gameOver = false;
    private boolean gameOverPromptShown = false;

    private boolean threefoldPromptDeclined = false;
    private boolean fiftyMovePromptDeclined = false;
    private int lastDeclinedThreefoldCount = 0;
    private int lastDeclinedFiftyMoveClock = 0;

    private Runnable returnToLauncher = () -> { };
    private Runnable onNewGame = this::resetGame;

    /**
     * Constructs a chess panel configured for the given mode and bound to a status label.
     *
     * @param mode operating mode (GAME or ANALYSIS)
     * @param statusLabel shared status label updated as moves or game states change
     */
    @SuppressWarnings("unused")
	public ChessPanel(Mode mode, JLabel statusLabel) {
        this.mode = (mode != null) ? mode : Mode.GAME;
        this.statusLabel = statusLabel;
        setLayout(new BorderLayout());

        BoardCanvas boardCanvas = new BoardCanvas();
        JPanel boardWrapper = new JPanel(new BorderLayout());
        boardWrapper.setBackground(new Color(45, 45, 48));
        boardWrapper.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        boardWrapper.add(boardCanvas, BorderLayout.CENTER);
        add(boardWrapper, BorderLayout.CENTER);

        moveHistoryArea = new JTextArea(18, 22);
        moveHistoryArea.setEditable(false);
        moveHistoryArea.setFont(new Font("Monospaced", Font.PLAIN, 13));
        moveHistoryArea.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));

        firstMoveButton = new JButton("|<");
        prevMoveButton = new JButton("<");
        nextMoveButton = new JButton(">");
        lastMoveButton = new JButton(">|");
        playToggleButton = new JButton("Play");
        flipBoardButton = new JButton("Flip");
        uploadPgnButton = new JButton("Upload PGN");
        clearPgnButton = new JButton("Clear PGN");
        exportPgnButton = new JButton("Save PGN");

        firstMoveButton.setToolTipText("Jump to the start of the game (Home)");
        prevMoveButton.setToolTipText("Step back one move (Left Arrow)");
        nextMoveButton.setToolTipText("Step forward one move (Right Arrow)");
        lastMoveButton.setToolTipText("Jump to the latest move (End)");
        playToggleButton.setToolTipText("Play or pause automatic move replay");
        flipBoardButton.setToolTipText("Flip board orientation");
        uploadPgnButton.setToolTipText("Load a .pgn file into Analysis Mode");
        clearPgnButton.setToolTipText("Clear analysis moves/PGN and reset board");
        exportPgnButton.setToolTipText("Export the game to a .pgn file");

        firstMoveButton.addActionListener(e -> goToPly(0));
        prevMoveButton.addActionListener(e -> goToPly(viewPly - 1));
        nextMoveButton.addActionListener(e -> goToPly(viewPly + 1));
        lastMoveButton.addActionListener(e -> goToPly(liveBoard.getTotalMoves()));
        playToggleButton.addActionListener(e -> toggleAutoPlay());
        flipBoardButton.addActionListener(e -> flipBoard());
        uploadPgnButton.addActionListener(e -> promptUploadPgn());
        clearPgnButton.addActionListener(e -> resetGame());
        exportPgnButton.addActionListener(e -> exportPgnFile());

        // Auto-play steps forward one ply at a time and stops automatically at the end of the line.
        autoPlayTimer = new Timer(650, e -> {
            if (viewPly < liveBoard.getTotalMoves()) {
                goToPly(viewPly + 1);
            } else {
                stopAutoPlay();
            }
        });

        plyIndicatorLabel = new JLabel("Start (Ply 0 / 0)", SwingConstants.CENTER);
        plyIndicatorLabel.setFont(new Font("SansSerif", Font.BOLD, 12));
        plyIndicatorLabel.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));

        // Only Analysis Mode exposes replay transport controls, PGN import/clear actions,
        // click-to-jump move history, and keyboard ply navigation.
        if (this.mode == Mode.ANALYSIS) {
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

            JPanel replayControls = new JPanel(new BorderLayout());
            replayControls.add(plyIndicatorLabel, BorderLayout.NORTH);
            replayControls.add(navRow, BorderLayout.CENTER);
            replayControls.add(analysisRow, BorderLayout.SOUTH);

            JPanel historyPanel = new JPanel(new BorderLayout());
            historyPanel.setBorder(BorderFactory.createTitledBorder("Analysis Move History"));
            historyPanel.add(new JScrollPane(moveHistoryArea), BorderLayout.CENTER);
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
     * Toggles whether the board is rendered from Black's perspective and repaints the view.
     */
    public void flipBoard() {
        boardFlipped = !boardFlipped;
        repaint();
    }

    /**
     * Binds Left, Right, Home, and End keys for ply navigation when in Analysis Mode.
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
                goToPly(liveBoard.getTotalMoves());
            }
        });
    }

    /**
     * Opens a file chooser to load a PGN file into Analysis Mode and warns on partial loads.
     */
    public void promptUploadPgn() {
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
                // Alert the user when a PGN is partially valid so they know later moves were not loaded.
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
     * Maps a character offset inside the move history text area back to its 1-based half-move index.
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

        // Walk whitespace-delimited tokens and ignore full-move numbers and result markers
        // so clicking a move string maps accurately to the ply that move created.
        while (i < n && ply < totalPlies) {
            while (i < n && Character.isWhitespace(text.charAt(i))) i++;
            if (i >= n) break;

            int start = i;
            while (i < n && !Character.isWhitespace(text.charAt(i))) i++;
            String token = text.substring(start, i);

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
     * Clears tracked draw-offer refusal counters when a game resets or loads a new PGN.
     */
    private void resetDrawPromptState() {
        threefoldPromptDeclined = false;
        fiftyMovePromptDeclined = false;
        lastDeclinedThreefoldCount = 0;
        lastDeclinedFiftyMoveClock = 0;
    }

    /**
     * Sets the callback invoked when the user exits to the launcher screen.
     *
     * @param returnToLauncher callback to return to the main menu, or null for a no-op
     */
    public void setReturnToLauncher(Runnable returnToLauncher) {
        this.returnToLauncher = (returnToLauncher != null) ? returnToLauncher : () -> { };
    }

    /**
     * Sets the callback invoked when the user chooses to start a new game from a dialog.
     *
     * @param onNewGame callback to start a fresh game, or null to default to resetGame
     */
    public void setOnNewGame(Runnable onNewGame) {
        this.onNewGame = (onNewGame != null) ? onNewGame : this::resetGame;
    }

    /**
     * Loads a PGN string into the live board, refreshes all UI controls, and returns the load summary.
     *
     * @param pgnText PGN text to parse
     * @return result details from loading the PGN moves
     */
    public ChessBoard.PgnLoadResult loadPgnText(String pgnText) {
        stopAutoPlay();
        ChessBoard.PgnLoadResult result = liveBoard.loadPgnMoves(pgnText);
        displayedBoard = liveBoard;
        viewPly = liveBoard.getTotalMoves();
        // Keep gameOverPromptShown aligned with current gameOver so loading a PGN does not
        // pop up a stale end-of-game dialog from a prior game or re-trigger on a finished PGN.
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
     * Prompts the user to save the current game as a PGN file with overwrite confirmation.
     */
    public void exportPgnFile() {
        stopAutoPlay();

        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Export Game as PGN");
        chooser.setFileFilter(new FileNameExtensionFilter("Portable Game Notation (*.pgn)", "pgn"));
        chooser.setSelectedFile(new File("chess-game.pgn"));

        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;

        File targetFile = chooser.getSelectedFile();
        // Append the .pgn suffix automatically if the user omitted an extension.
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
        String pgnContent = liveBoard.toPgnDocument(
            "FIDE Chess Game",
            "FIDE Chess App",
            dateString,
            "White",
            "Black"
        );

        try {
            Files.writeString(targetFile.toPath(), pgnContent, StandardCharsets.UTF_8);
            statusLabel.setText("Exported PGN to " + targetFile.getName() + " | " + buildStatusSuffix());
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
     * Moves the Analysis Mode view to the target ply, clamping within the recorded move range.
     *
     * @param targetPly desired half-move index to view
     */
    public void goToPly(int targetPly) {
        if (mode != Mode.ANALYSIS) return;
        int maxPly = liveBoard.getTotalMoves();
        int clamped = Math.max(0, Math.min(targetPly, maxPly));
        clearSelection();

        viewPly = clamped;
        // Reuse liveBoard directly at the latest ply so subsequent moves mutate the live history.
        displayedBoard = (viewPly == maxPly) ? liveBoard : liveBoard.boardAtPly(viewPly);

        if (viewPly >= maxPly) stopAutoPlay();

        updateMoveHistoryView();
        refreshStatus();
        updateReplayControls();
        repaint();
    }

    /**
     * Starts or pauses automatic step-by-step replay in Analysis Mode.
     */
    private void toggleAutoPlay() {
        if (autoPlayTimer.isRunning()) {
            stopAutoPlay();
        } else {
            if (liveBoard.getTotalMoves() == 0) return;
            // Restart from ply 0 if the user clicks Play while already at the end of the game.
            if (viewPly >= liveBoard.getTotalMoves()) goToPly(0);
            playToggleButton.setText("Pause");
            autoPlayTimer.start();
        }
    }

    /**
     * Stops automatic replay and restores the play button label.
     */
    private void stopAutoPlay() {
        if (autoPlayTimer.isRunning()) autoPlayTimer.stop();
        playToggleButton.setText("Play");
    }

    /**
     * Indicates whether Analysis Mode is currently inspecting an earlier ply rather than the latest move.
     */
    private boolean isViewingHistory() {
        return mode == Mode.ANALYSIS && viewPly < liveBoard.getTotalMoves();
    }

    /**
     * Prompts the opponent to accept or decline a draw offer from the side whose turn it is.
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
     * Confirms and processes a resignation by the side whose turn it is in Game Mode.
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
     * Processes a board square click to execute a selected legal move or select a friendly piece.
     */
    private void handleSquareClick(int row, int col) {
        if (mode == Mode.GAME && gameOver) return;
        stopAutoPlay();

        if (selectedRow != -1) {
            Move chosen = findMatchingMove(row, col);
            if (chosen != null) {
                Move finalMove = promptPromotionIfNeeded(chosen);
                // When editing from a historical ply in Analysis Mode, branch from viewPly so
                // abandoned future moves do not remain in the move history.
                if (mode == Mode.ANALYSIS && isViewingHistory()) {
                    liveBoard.branchFromPly(viewPly, finalMove);
                } else {
                    liveBoard.makeMove(finalMove);
                }
                viewPly = liveBoard.getTotalMoves();
                displayedBoard = liveBoard;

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
     * Refreshes the move history text area and scrolls to the end of the movetext.
     */
    private void updateMoveHistoryView() {
        moveHistoryArea.setText(liveBoard.getPgnMoveText());
        moveHistoryArea.setCaretPosition(moveHistoryArea.getDocument().getLength());
    }

    /**
     * Updates the ply label and enables or disables navigation buttons in Analysis Mode.
     */
    private void updateReplayControls() {
        if (mode != Mode.ANALYSIS) return;

        int total = liveBoard.getTotalMoves();
        // Add 1 before dividing by 2 so ply 1 maps to full move 1, ply 2 to move 1, and ply 3 to move 2.
        int fullMove = (viewPly + 1) / 2;
        String stageText;
        if (viewPly == 0) {
            stageText = "Start (0 / " + total + " plies)";
        } else if (isViewingHistory()) {
            stageText = "Reviewing Move " + fullMove + " (" + viewPly + " / " + total + " plies)";
        } else {
            stageText = "Live Move " + fullMove + " (" + total + " / " + total + " plies)";
        }

        String nowResult = displayedBoard.getLiveBoardResultToken();
        String base = "Now: " + nowResult + " | " + stageText;
        if (liveBoard.hasUploadedPgnResult()) {
            plyIndicatorLabel.setText("PGN: " + liveBoard.getUploadedPgnResult() + " | " + base);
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
     * Prompts the current player to claim a draw when threefold repetition or the 50-move rule applies.
     */
    private void checkClaimableDraws() {
        int currentCount = liveBoard.getCurrentPositionCount();
        // Avoid nagging on every single subsequent move after a declined draw claim;
        // wait until another full repetition cycle occurs.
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
        // Wait for another 100 half-moves if the player declined a 50-move draw offer.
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
     * Records a draw on the live board, updates the UI, and offers New Game or Exit options.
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
     * Displays a game-over summary dialog once when a live game ends by checkmate, stalemate, resignation, or draw.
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
     * Returns the legal move targeting the given row and column, or null if none matches.
     */
    private Move findMatchingMove(int targetRow, int targetCol) {
        for (Move m : currentLegalMoves) {
            if (m.sameDestination(targetRow, targetCol)) return m;
        }
        return null;
    }

    /**
     * Asks the player to choose a promotion piece when a pawn move reaches the final rank.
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
     * Clears the currently selected square and its legal move destinations.
     */
    private void clearSelection() {
        selectedRow = -1;
        selectedCol = -1;
        currentLegalMoves = Collections.emptyList();
    }

    /**
     * Formats an uploaded PGN result prefix for Analysis Mode status messages.
     */
    private String formatUploadedResultPrefix() {
        if (mode != Mode.ANALYSIS || !liveBoard.hasUploadedPgnResult()) return "";
        return "PGN Result: " + liveBoard.getUploadedPgnResult() + " | ";
    }

    /**
     * Builds the trailing result and FIDE score portion of the status bar text.
     */
    private String buildStatusSuffix() {
        return "Live Result: " + displayedBoard.getLiveBoardResultToken()
            + " | Score (W-B): " + liveBoard.getFormattedFideScore();
    }

    /**
     * Synchronizes the status bar label and internal game-over state with the board.
     */
    public void refreshStatus() {
        String status = displayedBoard.getGameStatus();
        if (mode == Mode.ANALYSIS) {
            String pgnPrefix = formatUploadedResultPrefix();
            if (isViewingHistory()) {
                statusLabel.setText(pgnPrefix + "History View (" + viewPly + "/"
                    + liveBoard.getTotalMoves() + ") - " + status + " | " + buildStatusSuffix());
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
        // Allow a new game-over dialog only if the board is no longer at an end state
        // (for example, after resetting or branching into a playable position).
        if (!actualBoardEnd) gameOverPromptShown = false;
    }

    /**
     * Resets the board, move history, selection, and status back to a fresh game.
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
        refreshStatus();
        updateReplayControls();
        repaint();
    }

    /**
     * Renders the 8x8 chessboard, selection highlight, legal move dots, and Unicode pieces.
     */
    private class BoardCanvas extends JPanel {

        private static final long serialVersionUID = 1L;

        /**
         * Creates the board canvas and attaches mouse click handling for square selection and moves.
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

                    // Mirror both row and column when flipped so Black's perspective is rotated 180 degrees.
                    int row = boardFlipped ? (ChessBoard.SIZE - 1 - viewRow) : viewRow;
                    int col = boardFlipped ? (ChessBoard.SIZE - 1 - viewCol) : viewCol;
                    handleSquareClick(row, col);
                }
            });
        }

        /**
         * Computes a centered square board size and top-left offset that fits within the panel.
         */
        private BoardMetrics computeBoardMetrics() {
            int availableW = Math.max(1, getWidth());
            int availableH = Math.max(1, getHeight());
            // Use the smaller dimension so tiles stay square even when the panel is wider or taller.
            int boardSpan = Math.min(availableW, availableH);
            int tileSize = Math.max(MIN_TILE_SIZE, boardSpan / ChessBoard.SIZE);
            int totalBoardSize = tileSize * ChessBoard.SIZE;
            int offsetX = (availableW - totalBoardSize) / 2;
            int offsetY = (availableH - totalBoardSize) / 2;
            return new BoardMetrics(tileSize, offsetX, offsetY);
        }

        /**
         * Paints the squares, selected highlight, legal move indicators, and chess pieces.
         *
         * @param g graphics context provided by Swing
         */
        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g;
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            BoardMetrics metrics = computeBoardMetrics();
            int tileSize = metrics.tileSize;
            int ox = metrics.offsetX;
            int oy = metrics.offsetY;

            // Use a green board palette in Analysis Mode to distinguish review from live play.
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

                    // Add a subtle dark offset shadow on white pieces so they stay legible on light squares.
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
         * Stores computed pixel metrics for drawing the board centered inside the canvas.
         */
        private record BoardMetrics(int tileSize, int offsetX, int offsetY) { }
    }
}

