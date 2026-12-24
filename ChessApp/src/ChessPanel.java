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
 * Swing UI panel for an independent chess mode, supporting either live gameplay
 * or move-by-move analysis, multi-branch variation trees, and PGN import/export.
 *
 * @author Stanley Weng
 * @date Dec 23 2026
 */
public class ChessPanel extends JPanel {

    /**
     * Identifies whether the panel operates as a live game board or an analysis board.
     */
    public enum Mode {
        GAME,
        ANALYSIS
    }

    /**
     * Represents a single ply node in the Analysis Mode variation tree.
     * The root node represents the starting position (ply 0, moveFromParent = null).
     */
    private static final class GameNode {
        final GameNode parent;
        final Move moveFromParent;
        final String san;
        final int ply;
        final List<GameNode> children = new ArrayList<>();

        GameNode(GameNode parent, Move moveFromParent, String san, int ply) {
            this.parent = parent;
            this.moveFromParent = moveFromParent;
            this.san = san;
            this.ply = ply;
        }

        @SuppressWarnings("unused")
		boolean isRoot() {
            return parent == null;
        }

        GameNode mainChild() {
            return children.isEmpty() ? null : children.get(0);
        }

        GameNode findChild(Move move) {
            for (GameNode child : children) {
                if (movesEqual(child.moveFromParent, move)) {
                    return child;
                }
            }
            return null;
        }

        GameNode addOrGetChild(Move move, String san) {
            GameNode existing = findChild(move);
            if (existing != null) {
                return existing;
            }
            GameNode created = new GameNode(this, move, san, this.ply + 1);
            children.add(created);
            return created;
        }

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

    private static final long serialVersionUID = 1L;

    private static final int MIN_TILE_SIZE = 36;
    private static final int DEFAULT_TILE_SIZE = 76;
    private static final int PGN_LINE_LIMIT = 80;

    private final Mode mode;

    // In GAME mode, liveBoard is the authoritative board.
    // In ANALYSIS mode, analysisRoot + currentNode define the active variation branch,
    // and activeBranchBoard holds the materialized board along the active branch.
    private final ChessBoard liveBoard = new ChessBoard();
    private ChessBoard activeBranchBoard = new ChessBoard();
    private ChessBoard displayedBoard = liveBoard;

    private GameNode analysisRoot = new GameNode(null, null, null, 0);
    private GameNode currentNode = analysisRoot;

    private boolean boardFlipped = false;
    private int viewPly = 0;

    private final JLabel statusLabel;
    private final JTextArea moveHistoryArea;
    private final JLabel plyIndicatorLabel;
    private final JComboBox<String> branchComboBox;
    private final List<GameNode> branchChoices = new ArrayList<>();
    private boolean updatingBranchCombo = false;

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

        moveHistoryArea = new JTextArea(18, 26);
        moveHistoryArea.setEditable(false);
        moveHistoryArea.setFont(new Font("Monospaced", Font.PLAIN, 13));
        moveHistoryArea.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));

        branchComboBox = new JComboBox<>();
        branchComboBox.setToolTipText("Switch between variations from the current position or active branch");
        branchComboBox.addActionListener(e -> {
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

    public Mode getMode() {
        return mode;
    }

    public void flipBoard() {
        boardFlipped = !boardFlipped;
        repaint();
    }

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

            if (token.matches("\\d+\\.+") || "1-0".equals(token) || "0-1".equals(token)
                || "1/2-1/2".equals(token) || "*".equals(token)) {
                continue;
            }

            ply++;
            if (offset >= start && offset < i) return ply;
        }
        return -1;
    }

    private void resetDrawPromptState() {
        threefoldPromptDeclined = false;
        fiftyMovePromptDeclined = false;
        lastDeclinedThreefoldCount = 0;
        lastDeclinedFiftyMoveClock = 0;
    }

    public void setReturnToLauncher(Runnable returnToLauncher) {
        this.returnToLauncher = (returnToLauncher != null) ? returnToLauncher : () -> { };
    }

    public void setOnNewGame(Runnable onNewGame) {
        this.onNewGame = (onNewGame != null) ? onNewGame : this::resetGame;
    }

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
            if (scopeChoice == JOptionPane.CLOSED_OPTION) return;
            exportFullTree = (scopeChoice == 1);
        }

        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle(mode == Mode.ANALYSIS ? "Save Current Branch PGN" : "Export Game as PGN");
        chooser.setFileFilter(new FileNameExtensionFilter("Portable Game Notation (*.pgn)", "pgn"));
        chooser.setSelectedFile(new File(mode == Mode.ANALYSIS ? "chess-branch.pgn" : "chess-game.pgn"));

        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;

        File targetFile = chooser.getSelectedFile();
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
     */
    private String buildFullTreePgnMoveText(ChessBoard branchEndBoard) {
        StringBuilder sb = new StringBuilder();
        int[] lineLen = {0};
        appendTreeTokens(analysisRoot, sb, lineLen, true);
        appendWrappedToken(sb, lineLen, branchEndBoard.getLiveBoardResultToken());
        return sb.toString();
    }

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

        boolean nextNeedsBlackNum = !node.children.subList(1, node.children.size()).isEmpty();
        appendTreeTokens(mainChild, sb, lineLen, nextNeedsBlackNum);
    }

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

    private boolean treeHasVariations(GameNode node) {
        if (node.children.size() > 1) return true;
        for (GameNode child : node.children) {
            if (treeHasVariations(child)) return true;
        }
        return false;
    }

    /**
     * Returns nodes from root down to the end of the active branch (following mainChild() past currentNode).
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

    private int getActiveBranchTotalPlies() {
        if (mode != Mode.ANALYSIS) return liveBoard.getTotalMoves();
        List<GameNode> path = getActiveBranchPathToEnd();
        return Math.max(0, path.size() - 1);
    }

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
     * Updates activeBranchBoard so it reflects the full active branch from root to branch end,
     * and sets displayedBoard to the snapshot at viewPly.
     */
    private void syncActiveBranchBoardToCurrentNode() {
        activeBranchBoard = buildBoardForCurrentBranchEnd();
        int maxPly = getActiveBranchTotalPlies();
        viewPly = Math.max(0, Math.min(viewPly, maxPly));
        displayedBoard = (viewPly == maxPly) ? activeBranchBoard : activeBranchBoard.boardAtPly(viewPly);
    }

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

    private void toggleAutoPlay() {
        if (autoPlayTimer.isRunning()) {
            stopAutoPlay();
        } else {
            if (getActiveBranchTotalPlies() == 0) return;
            if (viewPly >= getActiveBranchTotalPlies()) goToPly(0);
            playToggleButton.setText("Pause");
            autoPlayTimer.start();
        }
    }

    private void stopAutoPlay() {
        if (autoPlayTimer.isRunning()) autoPlayTimer.stop();
        playToggleButton.setText("Play");
    }

    private boolean isViewingHistory() {
        if (mode != Mode.ANALYSIS) return false;
        return viewPly < getActiveBranchTotalPlies();
    }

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

    private void handleSquareClick(int row, int col) {
        if (mode == Mode.GAME && gameOver) return;
        stopAutoPlay();

        if (selectedRow != -1) {
            Move chosen = findMatchingMove(row, col);
            if (chosen != null) {
                Move finalMove = promptPromotionIfNeeded(chosen);

                if (mode == Mode.ANALYSIS) {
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

    private void updateMoveHistoryView() {
        if (mode == Mode.ANALYSIS) {
            moveHistoryArea.setText(buildCurrentBranchMoveListText());
        } else {
            moveHistoryArea.setText(liveBoard.getPgnMoveText());
        }
        moveHistoryArea.setCaretPosition(moveHistoryArea.getDocument().getLength());
        refreshBranchComboBox();
    }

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

    private boolean isAncestorOf(GameNode ancestor, GameNode node) {
        GameNode walk = node;
        while (walk != null) {
            if (walk == ancestor) return true;
            walk = walk.parent;
        }
        return false;
    }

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

    private Move findMatchingMove(int targetRow, int targetCol) {
        for (Move m : currentLegalMoves) {
            if (m.sameDestination(targetRow, targetCol)) return m;
        }
        return null;
    }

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

    private void clearSelection() {
        selectedRow = -1;
        selectedCol = -1;
        currentLegalMoves = Collections.emptyList();
    }

    private String formatUploadedResultPrefix() {
        if (mode != Mode.ANALYSIS || !activeBranchBoard.hasUploadedPgnResult()) return "";
        return "PGN Result: " + activeBranchBoard.getUploadedPgnResult() + " | ";
    }

    private String buildStatusSuffix() {
        ChessBoard scoreBoard = (mode == Mode.ANALYSIS) ? activeBranchBoard : liveBoard;
        return "Live Result: " + displayedBoard.getLiveBoardResultToken()
            + " | Score (W-B): " + scoreBoard.getFormattedFideScore();
    }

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
        if (!actualBoardEnd) gameOverPromptShown = false;
    }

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

    private class BoardCanvas extends JPanel {

        private static final long serialVersionUID = 1L;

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

                    int row = boardFlipped ? (ChessBoard.SIZE - 1 - viewRow) : viewRow;
                    int col = boardFlipped ? (ChessBoard.SIZE - 1 - viewCol) : viewCol;
                    handleSquareClick(row, col);
                }
            });
        }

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

        private record BoardMetrics(int tileSize, int offsetX, int offsetY) { }
    }
}