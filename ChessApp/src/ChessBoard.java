import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Core rules and game-state engine for an 8x8 FIDE-style chess game.
 *
 * Kept separate from the Swing UI so move legality, check and checkmate detection,
 * draw conditions, PGN parsing and export, and ply replay can be tested and maintained
 * independently.
 *
 * @author Stanley Weng
 * @date Dec 21 2026
 */
public class ChessBoard {

    public static final int SIZE = 8;
    private static final int PGN_LINE_LIMIT = 80;

    /**
     * Summarizes the outcome of loading a PGN string into the board state.
     *
     * @param loadedPlies number of valid half-moves applied before finishing or stopping
     * @param stoppedEarly true if parsing halted early due to an unrecognized move token
     * @param invalidToken the first token that could not be matched to a legal move, or null
     */
    public record PgnLoadResult(int loadedPlies, boolean stoppedEarly, String invalidToken) { }

    private Piece[][] grid = new Piece[SIZE][SIZE];
    public boolean whiteToMove = true;

    private int enPassantRow = -1;
    private int enPassantCol = -1;
    private int halfMoveClock = 0;

    private Map<String, Integer> positionCounts = new HashMap<>();
    private List<String> moveHistory = new ArrayList<>();
    private List<Move> playedMoves = new ArrayList<>();

    private boolean drawClaimed = false;
    private String drawReason = "";
    private boolean resigned = false;
    private boolean whiteResigned = false;
    private String forcedResultToken = "";
    private String uploadedPgnResult = "";

    /**
     * Constructs a new chess board initialized to the standard starting position.
     */
    public ChessBoard() {
        setupBoard();
    }

    /**
     * Private deep-copy constructor used to clone board state during move search and
     * legality checks without mutating the live position.
     */
    private ChessBoard(Piece[][] grid, boolean whiteToMove, int epRow, int epCol,
                       int halfMoveClock, Map<String, Integer> positionCounts,
                       List<String> moveHistory, List<Move> playedMoves,
                       boolean drawClaimed, String drawReason,
                       boolean resigned, boolean whiteResigned,
                       String forcedResultToken, String uploadedPgnResult) {
        for (int r = 0; r < SIZE; r++) {
            for (int c = 0; c < SIZE; c++) {
                this.grid[r][c] = (grid[r][c] != null) ? grid[r][c].copy() : null;
            }
        }
        this.whiteToMove = whiteToMove;
        this.enPassantRow = epRow;
        this.enPassantCol = epCol;
        this.halfMoveClock = halfMoveClock;
        this.positionCounts = new HashMap<>(positionCounts);
        this.moveHistory = new ArrayList<>(moveHistory);
        this.playedMoves = new ArrayList<>(playedMoves);
        this.drawClaimed = drawClaimed;
        this.drawReason = drawReason;
        this.resigned = resigned;
        this.whiteResigned = whiteResigned;
        this.forcedResultToken = forcedResultToken;
        this.uploadedPgnResult = uploadedPgnResult;
    }

    /**
     * Creates an independent deep copy of this chess board and its game history.
     *
     * @return a cloned chess board instance
     */
    public ChessBoard copy() {
        return new ChessBoard(
            grid, whiteToMove, enPassantRow, enPassantCol,
            halfMoveClock, positionCounts, moveHistory, playedMoves,
            drawClaimed, drawReason, resigned, whiteResigned,
            forcedResultToken, uploadedPgnResult
        );
    }

    /**
     * Resets the board, clocks, move history, and repetition tracker to the opening position.
     */
    public void setupBoard() {
        grid = new Piece[SIZE][SIZE];
        whiteToMove = true;
        enPassantRow = -1;
        enPassantCol = -1;
        halfMoveClock = 0;
        drawClaimed = false;
        drawReason = "";
        resigned = false;
        whiteResigned = false;
        forcedResultToken = "";
        uploadedPgnResult = "";
        positionCounts = new HashMap<>();
        moveHistory = new ArrayList<>();
        playedMoves = new ArrayList<>();

        Piece.Type[] backRank = {
            Piece.Type.ROOK, Piece.Type.KNIGHT, Piece.Type.BISHOP, Piece.Type.QUEEN,
            Piece.Type.KING, Piece.Type.BISHOP, Piece.Type.KNIGHT, Piece.Type.ROOK
        };

        // Row 0 is rank 8 (Black's back rank) and row 7 is rank 1 (White's back rank),
        // matching standard top-down 2D array indexing on a chessboard.
        for (int c = 0; c < SIZE; c++) {
            grid[0][c] = new Piece(backRank[c], false);
            grid[1][c] = new Piece(Piece.Type.PAWN, false);
            grid[6][c] = new Piece(Piece.Type.PAWN, true);
            grid[7][c] = new Piece(backRank[c], true);
        }

        recordCurrentPosition();
    }

    /**
     * Truncates future moves after the given ply and plays the next move to start a new variation branch.
     *
     * @param plyCount the half-move index from which the game should branch
     * @param nextMove the legal move that starts the new continuation
     */
    public void branchFromPly(int plyCount, Move nextMove) {
        int clamped = Math.max(0, Math.min(plyCount, playedMoves.size()));
        List<Move> prefix = new ArrayList<>(playedMoves.subList(0, clamped));
        String savedUploadedResult = this.uploadedPgnResult;

        // Replaying from the start rather than slicing lists in place prevents stale hasMoved flags,
        // old en passant squares, and inflated repetition counts from the discarded moves.
        setupBoard();
        this.uploadedPgnResult = savedUploadedResult;
        for (Move m : prefix) {
            makeMove(m);
        }
        makeMove(nextMove);
    }

    /**
     * Returns the result header or termination token extracted from an uploaded PGN.
     *
     * @return the parsed PGN result string, or an empty string if none was found
     */
    public String getUploadedPgnResult() {
        return uploadedPgnResult;
    }

    /**
     * Checks whether an uploaded PGN included a non-blank game result.
     *
     * @return true if an uploaded PGN result is present
     */
    public boolean hasUploadedPgnResult() {
        return uploadedPgnResult != null && !uploadedPgnResult.isBlank();
    }

    /**
     * Builds a temporary board representing the position immediately after the given number of half-moves.
     *
     * @param plyCount target number of half-moves to replay from the start
     * @return a board positioned at the requested ply
     */
    public ChessBoard boardAtPly(int plyCount) {
        int clamped = Math.max(0, Math.min(plyCount, playedMoves.size()));
        ChessBoard replay = new ChessBoard();
        for (int i = 0; i < clamped; i++) {
            replay.makeMove(playedMoves.get(i));
        }
        return replay;
    }

    /**
     * Returns the total number of half-moves recorded in the move history.
     *
     * @return the number of played plies
     */
    public int getTotalMoves() {
        return moveHistory.size();
    }

    /**
     * Returns an unmodifiable view of the recorded SAN move notations.
     *
     * @return an unmodifiable list of move strings
     */
    public List<String> getMoveHistory() {
        return Collections.unmodifiableList(moveHistory);
    }

    /**
     * Formats played moves into numbered full-move lines suitable for display.
     *
     * @return a newline-separated move list, or an empty string if no moves were played
     */
    public String getFormattedMoveList() {
        if (moveHistory.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < moveHistory.size(); i += 2) {
            int moveNumber = (i / 2) + 1;
            sb.append(moveNumber).append(". ").append(moveHistory.get(i));
            if (i + 1 < moveHistory.size()) {
                sb.append(" ").append(moveHistory.get(i + 1));
            }
            if (i + 2 < moveHistory.size()) {
                sb.append("\n");
            }
        }
        return sb.toString();
    }

    /**
     * Appends a PGN token while wrapping lines before they exceed the PGN line length limit.
     */
    private void appendWrappedToken(StringBuilder sb, int[] lineLength, String token) {
        if (token == null || token.isEmpty()) {
            return;
        }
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
     * Builds the PGN movetext section, including move numbers and the game termination marker.
     *
     * @return wrapped PGN movetext string
     */
    public String getPgnMoveText() {
        StringBuilder sb = new StringBuilder();
        int[] lineLength = {0};

        for (int i = 0; i < moveHistory.size(); i++) {
            String token;
            if (i % 2 == 0) {
                int moveNumber = (i / 2) + 1;
                token = moveNumber + ". " + moveHistory.get(i);
            } else {
                token = moveHistory.get(i);
            }
            appendWrappedToken(sb, lineLength, token);
        }

        // Standard PGN movetext ends with "*" rather than an empty space when no result is decided yet.
        String resultToken = getPgnResultToken();
        String termination = resultToken.isEmpty() ? "*" : resultToken;
        appendWrappedToken(sb, lineLength, termination);
        return sb.toString();
    }

    /**
     * Returns the PGN result token when the board has reached a decisive or drawn end state.
     *
     * @return "1-0", "0-1", "1/2-1/2", or an empty string if still undecided
     */
    public String getPgnResultToken() {
        if (drawClaimed) {
            return "1/2-1/2";
        }
        if (resigned) {
            return whiteResigned ? "0-1" : "1-0";
        }
        if ("1-0".equals(forcedResultToken) || "0-1".equals(forcedResultToken)) {
            return forcedResultToken;
        }
        boolean sideToMove = whiteToMove;
        boolean inCheck = isKingInCheck(sideToMove);
        boolean hasMoves = hasAnyLegalMove(sideToMove);
        if (!hasMoves && inCheck) {
            return sideToMove ? "0-1" : "1-0";
        }
        if (!hasMoves || isInsufficientMaterial()) {
            return "1/2-1/2";
        }
        return "";
    }

    /**
     * Returns the current result token for the live board, using "*" while the game is in progress.
     *
     * @return "1-0", "0-1", "1/2-1/2", or "*"
     */
    public String getLiveBoardResultToken() {
        String resultToken = getPgnResultToken();
        return resultToken.isEmpty() ? "*" : resultToken;
    }

    /**
     * Returns White's current FIDE score based on the game result.
     *
     * @return 1.0 for a win, 0.5 for a draw, or 0.0 otherwise
     */
    public double getWhiteScore() {
        String token = getPgnResultToken();
        if ("1-0".equals(token)) return 1.0;
        if ("1/2-1/2".equals(token)) return 0.5;
        return 0.0;
    }

    /**
     * Returns Black's current FIDE score based on the game result.
     *
     * @return 1.0 for a win, 0.5 for a draw, or 0.0 otherwise
     */
    public double getBlackScore() {
        String token = getPgnResultToken();
        if ("0-1".equals(token)) return 1.0;
        if ("1/2-1/2".equals(token)) return 0.5;
        return 0.0;
    }

    /**
     * Formats White and Black FIDE points together for display in UI dialogs and status bars.
     *
     * @return score string formatted as "White - Black"
     */
    public String getFormattedFideScore() {
        return formatFidePoints(getWhiteScore()) + " - " + formatFidePoints(getBlackScore());
    }

    /**
     * Formats a single player's FIDE point total without trailing unnecessary decimals.
     */
    private String formatFidePoints(double points) {
        if (Math.abs(points - 1.0) < 1e-6) return "1";
        if (Math.abs(points - 0.5) < 1e-6) return "0.5";
        return "0";
    }

    /**
     * Generates a complete PGN document with Seven Tag Roster headers and move text.
     *
     * @param event event name tag value
     * @param site site name tag value
     * @param date game date in YYYY.MM.DD format
     * @param white White player name tag value
     * @param black Black player name tag value
     * @return full PGN document string
     */
    public String toPgnDocument(String event, String site, String date, String white, String black) {
        String resultToken = getPgnResultToken();
        String pgnResult = resultToken.isEmpty() ? "*" : resultToken;

        StringBuilder sb = new StringBuilder();
        sb.append("[Event \"").append(escapePgnTag(event, "?")).append("\"]\n");
        sb.append("[Site \"").append(escapePgnTag(site, "?")).append("\"]\n");
        sb.append("[Date \"").append(sanitizePgnDate(date)).append("\"]\n");
        sb.append("[Round \"-\"]\n");
        sb.append("[White \"").append(escapePgnTag(white, "?")).append("\"]\n");
        sb.append("[Black \"").append(escapePgnTag(black, "?")).append("\"]\n");
        sb.append("[Result \"").append(pgnResult).append("\"]\n\n");
        sb.append(getPgnMoveText()).append("\n");
        return sb.toString();
    }

    /**
     * Sanitizes a PGN tag value to printable ASCII and escapes quotes and backslashes.
     */
    private String escapePgnTag(String value, String fallback) {
        if (value == null || value.trim().isEmpty()) {
            return fallback;
        }
        StringBuilder ascii = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            // Restrict tags to printable ASCII and escape quotes/backslashes so malformed
            // characters cannot break the PGN header bracket syntax.
            if (ch == '\\' || ch == '"') {
                ascii.append('\\').append(ch);
            } else if (ch >= 32 && ch <= 126) {
                ascii.append(ch);
            }
        }
        String cleaned = ascii.toString().trim();
        return cleaned.isEmpty() ? fallback : cleaned;
    }

    /**
     * Normalizes a PGN date string into YYYY.MM.DD or falls back to question marks.
     */
    private String sanitizePgnDate(String date) {
        if (date == null || date.isBlank()) {
            return "????.??.??";
        }
        String trimmed = date.trim().replace('-', '.').replace('/', '.');
        if (trimmed.matches("(\\d{4}|\\?{4})\\.(\\d{2}|\\?{2})\\.(\\d{2}|\\?{2})")) {
            return trimmed;
        }
        return "????.??.??";
    }

    /**
     * Removes brace comments, semicolon comments, and parenthesized variations from PGN movetext.
     */
    private String stripCommentsAndVariations(String input) {
        StringBuilder out = new StringBuilder(input.length());
        int parenDepth = 0;
        boolean inBraceComment = false;
        boolean inLineComment = false;

        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);

            if (inLineComment) {
                if (ch == '\n' || ch == '\r') {
                    inLineComment = false;
                    out.append(' ');
                }
                continue;
            }
            if (inBraceComment) {
                if (ch == '}') {
                    inBraceComment = false;
                    out.append(' ');
                }
                continue;
            }
            if (ch == ';') {
                inLineComment = true;
                continue;
            }
            if (ch == '{') {
                inBraceComment = true;
                continue;
            }
            // Track parenthesis nesting so sub-variations inside an alternate line
            // do not close the outer variation early and leak sideline moves into the mainline.
            if (ch == '(') {
                parenDepth++;
                if (parenDepth == 1) out.append(' ');
                continue;
            }
            if (ch == ')') {
                if (parenDepth > 0) parenDepth--;
                continue;
            }
            if (parenDepth == 0) out.append(ch);
        }
        return out.toString();
    }

    /**
     * Extracts the game result from the Result header tag or the trailing movetext token.
     */
    private String extractPgnResult(String normalizedText, String cleanedMovetext) {
        Matcher matcher = Pattern
            .compile("(?im)^\\s*\\[Result\\s+\"([^\"]+)\"\\s*\\]\\s*$")
            .matcher(normalizedText);
        if (matcher.find()) {
            String tagVal = matcher.group(1).trim();
            if ("1-0".equals(tagVal) || "0-1".equals(tagVal)
                || "1/2-1/2".equals(tagVal) || "*".equals(tagVal)) {
                return tagVal;
            }
        }

        String[] parts = cleanedMovetext.trim().split("\\s+");
        for (int i = parts.length - 1; i >= 0; i--) {
            String tok = parts[i].trim();
            if ("1-0".equals(tok) || "0-1".equals(tok)
                || "1/2-1/2".equals(tok) || "*".equals(tok)) {
                return tok;
            }
        }
        return "";
    }

    /**
     * Parses a PGN string, applies legal SAN moves from the starting position, and records result metadata.
     *
     * @param pgnText raw PGN content containing tags, comments, or move text
     * @return a PgnLoadResult reporting loaded plies and any unrecognized token
     */
    public PgnLoadResult loadPgnMoves(String pgnText) {
        setupBoard();
        if (pgnText == null || pgnText.isBlank()) {
            return new PgnLoadResult(0, false, null);
        }

        // Normalize UTF-8 BOMs and Windows/classic line endings before running tag and comment regexes.
        String normalizedText = pgnText.replace("\uFEFF", "").replace("\r\n", "\n").replace("\r", "\n");
        String withoutTags = normalizedText.replaceAll("(?m)^\\s*\\[[^\\]]*\\]\\s*", " ");
        String withoutCommentsOrVars = stripCommentsAndVariations(withoutTags);
        // Strip Numeric Annotation Glyphs (such as $1 or $6) so annotation codes are ignored as tokens.
        String cleaned = withoutCommentsOrVars
            .replaceAll("\\$\\d+", " ")
            .trim();

        String parsedResult = extractPgnResult(normalizedText, cleaned);
        boolean sawDrawResult = "1/2-1/2".equals(parsedResult);
        int loadedCount = 0;

        for (String rawToken : cleaned.split("\\s+")) {
            String token = rawToken.trim();
            if (token.isEmpty()) continue;

            if ("1/2-1/2".equals(token)) {
                sawDrawResult = true;
                continue;
            }
            if (token.matches("\\d+\\.+") || "1-0".equals(token) || "0-1".equals(token)
                || "*".equals(token)) {
                continue;
            }

            // Handle compact PGNs where move numbers are attached directly to moves like "1.e4" or "12...Nf6".
            token = token.replaceFirst("^\\d+\\.+", "");
            if (token.isEmpty()) continue;

            Move matched = findLegalMoveForSan(token);
            if (matched == null) {
                this.uploadedPgnResult = parsedResult;
                return new PgnLoadResult(loadedCount, true, token);
            }
            makeMove(matched);
            loadedCount++;
        }

        // Preserve explicit PGN outcomes (such as resignation or agreed draws) even when the
        // recorded moves stop before checkmate, stalemate, or insufficient material on the board.
        if (sawDrawResult && !"1/2-1/2".equals(getPgnResultToken())) {
            claimDraw("agreed draw (PGN)");
        } else if (("1-0".equals(parsedResult) || "0-1".equals(parsedResult))
            && getPgnResultToken().isEmpty()) {
            forcedResultToken = parsedResult;
        }
        this.uploadedPgnResult = parsedResult;

        return new PgnLoadResult(loadedCount, false, null);
    }

    /**
     * Standardizes SAN move strings by stripping check/mate symbols, annotations, and castling variants.
     */
    private String normalizeSan(String san) {
        String trimmed = san.trim()
            .replaceAll("\\s+", "")
            .replaceAll("[+#!?]+$", "")
            .replace("=", "");
        if ("0-0".equalsIgnoreCase(trimmed) || "o-o".equalsIgnoreCase(trimmed)) {
            return "O-O";
        }
        if ("0-0-0".equalsIgnoreCase(trimmed) || "o-o-o".equalsIgnoreCase(trimmed)) {
            return "O-O-O";
        }
        return trimmed;
    }

    /**
     * Finds the legal move for the side to move whose SAN matches the given string.
     */
    private Move findLegalMoveForSan(String san) {
        String normalized = normalizeSan(san);
        List<Move> candidates = new ArrayList<>();

        for (int r = 0; r < SIZE; r++) {
            for (int c = 0; c < SIZE; c++) {
                Piece p = getPiece(r, c);
                if (p != null && p.isWhite == whiteToMove) {
                    candidates.addAll(getLegalMovesForPiece(r, c));
                }
            }
        }

        // Match against generated SAN rather than hand-parsing tokens so legality, promotion,
        // and disambiguation rules stay in one place.
        for (Move candidate : candidates) {
            String candidateSan = normalizeSan(formatMoveNotation(candidate));
            if (candidateSan.equals(normalized)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * Converts 0-based board coordinates into algebraic square notation such as "e4".
     */
    private String toSquareName(int r, int c) {
        char file = (char) ('a' + c);
        int rank = SIZE - r;
        return "" + file + rank;
    }

    /**
     * Formats a candidate move in Standard Algebraic Notation, including disambiguation and check suffixes.
     */
    private String formatMoveNotation(Move m) {
        Piece moving = grid[m.fromRow][m.fromCol];
        if (moving == null) {
            return toSquareName(m.fromRow, m.fromCol) + "-" + toSquareName(m.toRow, m.toCol);
        }

        String notation;
        if (m.isCastling) {
            notation = (m.toCol == 6) ? "O-O" : "O-O-O";
        } else {
            boolean isCapture = (grid[m.toRow][m.toCol] != null) || m.isEnPassant;
            String dest = toSquareName(m.toRow, m.toCol);

            if (moving.type == Piece.Type.PAWN) {
                if (isCapture) {
                    char fromFile = (char) ('a' + m.fromCol);
                    notation = fromFile + "x" + dest;
                } else {
                    notation = dest;
                }
                if (m.promotionType != null) {
                    notation += "=" + pieceLetter(m.promotionType);
                }
            } else {
                String disambiguation = buildDisambiguation(m, moving);
                notation = pieceLetter(moving.type) + disambiguation + (isCapture ? "x" : "") + dest;
            }
        }

        // Evaluate the resulting board state to append '+' for check or '#' for checkmate.
        ChessBoard after = this.copy();
        after.applyMoveInternal(m);
        after.whiteToMove = !moving.isWhite;
        boolean opponentInCheck = after.isKingInCheck(!moving.isWhite);
        boolean opponentHasMoves = after.hasAnyLegalMove(!moving.isWhite);
        if (opponentInCheck && !opponentHasMoves) {
            notation += "#";
        } else if (opponentInCheck) {
            notation += "+";
        }
        return notation;
    }

    /**
     * Builds file, rank, or file-and-rank disambiguation when multiple identical pieces can reach the same square.
     */
    private String buildDisambiguation(Move targetMove, Piece moving) {
        List<Move> ambiguousSources = new ArrayList<>();
        for (int r = 0; r < SIZE; r++) {
            for (int c = 0; c < SIZE; c++) {
                if (r == targetMove.fromRow && c == targetMove.fromCol) continue;
                Piece candidate = grid[r][c];
                if (candidate != null && candidate.isWhite == moving.isWhite && candidate.type == moving.type) {
                    for (Move legal : getLegalMovesForPiece(r, c)) {
                        if (legal.toRow == targetMove.toRow && legal.toCol == targetMove.toCol) {
                            ambiguousSources.add(legal);
                            break;
                        }
                    }
                }
            }
        }

        if (ambiguousSources.isEmpty()) return "";

        boolean sameFileExists = false;
        boolean sameRankExists = false;
        for (Move other : ambiguousSources) {
            if (other.fromCol == targetMove.fromCol) sameFileExists = true;
            if (other.fromRow == targetMove.fromRow) sameRankExists = true;
        }

        // SAN disambiguation prefers the departure file first, uses the rank when files match,
        // and includes both coordinates only when neither alone uniquely identifies the piece.
        char fromFile = (char) ('a' + targetMove.fromCol);
        int fromRank = SIZE - targetMove.fromRow;
        if (!sameFileExists) return String.valueOf(fromFile);
        if (!sameRankExists) return String.valueOf(fromRank);
        return "" + fromFile + fromRank;
    }

    /**
     * Maps a piece type enum to its standard English SAN piece letter.
     */
    private char pieceLetter(Piece.Type type) {
        return switch (type) {
            case KING -> 'K';
            case QUEEN -> 'Q';
            case ROOK -> 'R';
            case BISHOP -> 'B';
            case KNIGHT -> 'N';
            case PAWN -> 'P';
        };
    }

    /**
     * Returns the piece at the given row and column, or null if empty or out of bounds.
     *
     * @param r row index from 0 to 7
     * @param c column index from 0 to 7
     * @return the piece on the square, or null
     */
    public Piece getPiece(int r, int c) {
        if (!inBounds(r, c)) return null;
        return grid[r][c];
    }

    /**
     * Checks whether a row and column lie within the 8x8 board.
     *
     * @param r row index to check
     * @param c column index to check
     * @return true if both indices are within bounds
     */
    public boolean inBounds(int r, int c) {
        return r >= 0 && r < SIZE && c >= 0 && c < SIZE;
    }

    /**
     * Computes all legal moves for the piece at the given square, filtering out moves that leave its king in check.
     *
     * @param r starting row index of the piece
     * @param c starting column index of the piece
     * @return list of legal moves for the piece
     */
    public List<Move> getLegalMovesForPiece(int r, int c) {
        List<Move> legal = new ArrayList<>();
        Piece p = getPiece(r, c);
        if (p == null || p.isWhite != whiteToMove) return legal;

        // Filter pseudo-legal moves by simulating each on a copy so pinned pieces cannot
        // expose their king and moves out of check must resolve the threat.
        for (Move m : getPseudoLegalMoves(r, c, p)) {
            ChessBoard next = this.copy();
            next.applyMoveInternal(m);
            if (!next.isKingInCheck(p.isWhite)) {
                legal.add(m);
            }
        }
        return legal;
    }

    /**
     * Checks whether the specified side has at least one legal move available.
     *
     * @param forWhite true to check White, false to check Black
     * @return true if at least one legal move exists
     */
    public boolean hasAnyLegalMove(boolean forWhite) {
        for (int r = 0; r < SIZE; r++) {
            for (int c = 0; c < SIZE; c++) {
                Piece p = grid[r][c];
                if (p != null && p.isWhite == forWhite) {
                    if (!getLegalMovesForPiece(r, c).isEmpty()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Determines whether the king of the requested color is currently under attack.
     *
     * @param whiteKing true to check White's king, false for Black's king
     * @return true if the king is in check
     */
    public boolean isKingInCheck(boolean whiteKing) {
        int kingR = -1, kingC = -1;
        for (int r = 0; r < SIZE; r++) {
            for (int c = 0; c < SIZE; c++) {
                Piece p = grid[r][c];
                if (p != null && p.type == Piece.Type.KING && p.isWhite == whiteKing) {
                    kingR = r;
                    kingC = c;
                    break;
                }
            }
        }
        if (kingR == -1) return false;
        return isSquareAttacked(kingR, kingC, !whiteKing);
    }

    /**
     * Checks whether any piece of the given color attacks the target square.
     *
     * @param targetR target square row index
     * @param targetC target square column index
     * @param byWhite true to test attacks by White, false for Black
     * @return true if the square is attacked by that side
     */
    public boolean isSquareAttacked(int targetR, int targetC, boolean byWhite) {
        for (int r = 0; r < SIZE; r++) {
            for (int c = 0; c < SIZE; c++) {
                Piece p = grid[r][c];
                if (p != null && p.isWhite == byWhite) {
                    if (attacksSquare(r, c, p, targetR, targetC)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Checks geometric attack coverage from a piece at a given square to a target square.
     */
    private boolean attacksSquare(int r, int c, Piece p, int tr, int tc) {
        return switch (p.type) {
            case PAWN -> {
                // White moves toward row 0 (up the board), while Black moves toward row 7 (down the board).
                int dir = p.isWhite ? -1 : 1;
                yield (r + dir == tr) && (Math.abs(c - tc) == 1);
            }
            case KNIGHT -> {
                int dr = Math.abs(r - tr);
                int dc = Math.abs(c - tc);
                yield (dr == 2 && dc == 1) || (dr == 1 && dc == 2);
            }
            case KING -> Math.abs(r - tr) <= 1 && Math.abs(c - tc) <= 1 && !(r == tr && c == tc);
            case ROOK -> rayAttacks(r, c, tr, tc, new int[][]{{1,0},{-1,0},{0,1},{0,-1}});
            case BISHOP -> rayAttacks(r, c, tr, tc, new int[][]{{1,1},{1,-1},{-1,1},{-1,-1}});
            case QUEEN -> rayAttacks(r, c, tr, tc, new int[][]{
                {1,0},{-1,0},{0,1},{0,-1},{1,1},{1,-1},{-1,1},{-1,-1}
            });
        };
    }

    /**
     * Traces sliding rays in each direction until reaching the target square or a blocking piece.
     */
    private boolean rayAttacks(int r, int c, int tr, int tc, int[][] dirs) {
        for (int[] d : dirs) {
            int nr = r + d[0];
            int nc = c + d[1];
            while (inBounds(nr, nc)) {
                if (nr == tr && nc == tc) return true;
                // A blocking piece stops the ray because sliding pieces cannot jump over units.
                if (grid[nr][nc] != null) break;
                nr += d[0];
                nc += d[1];
            }
        }
        return false;
    }

    /**
     * Generates pseudo-legal moves for a piece before checking whether its own king would be left in check.
     */
    private List<Move> getPseudoLegalMoves(int r, int c, Piece p) {
        List<Move> moves = new ArrayList<>();
        switch (p.type) {
            case PAWN -> addPawnMoves(r, c, p, moves);
            case KNIGHT -> addStepMoves(r, c, p, moves, new int[][]{
                {-2,-1},{-2,1},{-1,-2},{-1,2},{1,-2},{1,2},{2,-1},{2,1}
            });
            case KING -> {
                addStepMoves(r, c, p, moves, new int[][]{
                    {-1,-1},{-1,0},{-1,1},{0,-1},{0,1},{1,-1},{1,0},{1,1}
                });
                addCastlingMoves(r, c, p, moves);
            }
            case ROOK -> addSlidingMoves(r, c, p, moves, new int[][]{{1,0},{-1,0},{0,1},{0,-1}});
            case BISHOP -> addSlidingMoves(r, c, p, moves, new int[][]{{1,1},{1,-1},{-1,1},{-1,-1}});
            case QUEEN -> addSlidingMoves(r, c, p, moves, new int[][]{
                {1,0},{-1,0},{0,1},{0,-1},{1,1},{1,-1},{-1,1},{-1,-1}
            });
        }
        return moves;
    }

    /**
     * Adds single pushes, double initial pushes, diagonal captures, en passant, and promotions for a pawn.
     */
    private void addPawnMoves(int r, int c, Piece p, List<Move> moves) {
        int dir = p.isWhite ? -1 : 1;
        int startRow = p.isWhite ? 6 : 1;
        int promoRow = p.isWhite ? 0 : 7;

        int oneStep = r + dir;
        if (inBounds(oneStep, c) && grid[oneStep][c] == null) {
            addPawnForwardOrPromo(r, c, oneStep, c, promoRow, moves);
            int twoStep = r + 2 * dir;
            if (r == startRow && inBounds(twoStep, c) && grid[twoStep][c] == null) {
                moves.add(new Move(r, c, twoStep, c));
            }
        }

        for (int dc : new int[]{-1, 1}) {
            int nc = c + dc;
            if (!inBounds(oneStep, nc)) continue;
            Piece target = grid[oneStep][nc];
            if (target != null && target.isWhite != p.isWhite) {
                addPawnForwardOrPromo(r, c, oneStep, nc, promoRow, moves);
            } else if (oneStep == enPassantRow && nc == enPassantCol) {
                moves.add(new Move(r, c, oneStep, nc, false, true, null));
            }
        }
    }

    /**
     * Expands a pawn destination into four promotion choices when it reaches the back rank.
     */
    private void addPawnForwardOrPromo(int r, int c, int tr, int tc, int promoRow, List<Move> moves) {
        if (tr == promoRow) {
            for (Piece.Type promo : new Piece.Type[]{
                Piece.Type.QUEEN, Piece.Type.ROOK, Piece.Type.BISHOP, Piece.Type.KNIGHT
            }) {
                moves.add(new Move(r, c, tr, tc, false, false, promo));
            }
        } else {
            moves.add(new Move(r, c, tr, tc));
        }
    }

    /**
     * Adds single-step moves (such as for knights and kings) to empty squares or enemy captures.
     */
    private void addStepMoves(int r, int c, Piece p, List<Move> moves, int[][] offsets) {
        for (int[] off : offsets) {
            int nr = r + off[0];
            int nc = c + off[1];
            if (!inBounds(nr, nc)) continue;
            Piece target = grid[nr][nc];
            if (target == null || target.isWhite != p.isWhite) {
                moves.add(new Move(r, c, nr, nc));
            }
        }
    }

    /**
     * Adds sliding moves along unobstructed rays for rooks, bishops, and queens.
     */
    private void addSlidingMoves(int r, int c, Piece p, List<Move> moves, int[][] dirs) {
        for (int[] d : dirs) {
            int nr = r + d[0];
            int nc = c + d[1];
            while (inBounds(nr, nc)) {
                Piece target = grid[nr][nc];
                if (target == null) {
                    moves.add(new Move(r, c, nr, nc));
                } else {
                    if (target.isWhite != p.isWhite) {
                        moves.add(new Move(r, c, nr, nc));
                    }
                    break;
                }
                nr += d[0];
                nc += d[1];
            }
        }
    }

    /**
     * Adds king-side and queen-side castling moves when FIDE castling conditions are met.
     */
    private void addCastlingMoves(int r, int c, Piece king, List<Move> moves) {
        if (king.hasMoved || c != 4) return;
        int homeRow = king.isWhite ? 7 : 0;
        if (r != homeRow) return;
        // FIDE rules prohibit castling out of check as well as across or into attacked squares.
        if (isKingInCheck(king.isWhite)) return;

        Piece kingRook = grid[homeRow][7];
        if (kingRook != null && kingRook.type == Piece.Type.ROOK && !kingRook.hasMoved) {
            if (grid[homeRow][5] == null && grid[homeRow][6] == null) {
                if (!isSquareAttacked(homeRow, 5, !king.isWhite)
                    && !isSquareAttacked(homeRow, 6, !king.isWhite)) {
                    moves.add(new Move(r, c, homeRow, 6, true, false, null));
                }
            }
        }

        Piece queenRook = grid[homeRow][0];
        if (queenRook != null && queenRook.type == Piece.Type.ROOK && !queenRook.hasMoved) {
            // Queen-side castling also requires the b-file square (col 1) to be vacant so the rook can pass.
            if (grid[homeRow][1] == null && grid[homeRow][2] == null && grid[homeRow][3] == null) {
                if (!isSquareAttacked(homeRow, 3, !king.isWhite)
                    && !isSquareAttacked(homeRow, 2, !king.isWhite)) {
                    moves.add(new Move(r, c, homeRow, 2, true, false, null));
                }
            }
        }
    }

    /**
     * Executes a legal move, updates history and clocks, switches turns, and records the position.
     *
     * @param m the move to apply to the board
     */
    public void makeMove(Move m) {
        // Generate SAN before mutating the grid so capture, disambiguation, and check
        // checks reflect the board state as the move is actually played.
        String notation = formatMoveNotation(m);
        Piece moving = grid[m.fromRow][m.fromCol];
        Piece target = grid[m.toRow][m.toCol];
        boolean isPawnMove = (moving != null && moving.type == Piece.Type.PAWN);
        boolean isCapture = (target != null) || m.isEnPassant;

        applyMoveInternal(m);
        playedMoves.add(m);
        moveHistory.add(notation);
        whiteToMove = !whiteToMove;

        // Reset the half-move clock on pawn moves and captures per the 50-move rule.
        if (isPawnMove || isCapture) {
            halfMoveClock = 0;
        } else {
            halfMoveClock++;
        }

        recordCurrentPosition();
    }

    /**
     * Mutates the board grid, en passant target, castling rook, and promotion piece for a move.
     */
    private void applyMoveInternal(Move m) {
        Piece moving = grid[m.fromRow][m.fromCol];
        grid[m.fromRow][m.fromCol] = null;

        // En passant captures are only legal on the immediate reply to a double pawn push.
        enPassantRow = -1;
        enPassantCol = -1;

        if (m.isEnPassant) {
            // The captured pawn is not on the landing square; it sits beside the capturing pawn's starting rank.
            grid[m.fromRow][m.toCol] = null;
        }

        if (m.isCastling) {
            if (m.toCol == 6) {
                Piece rook = grid[m.toRow][7];
                grid[m.toRow][7] = null;
                grid[m.toRow][5] = rook;
                if (rook != null) rook.hasMoved = true;
            } else if (m.toCol == 2) {
                Piece rook = grid[m.toRow][0];
                grid[m.toRow][0] = null;
                grid[m.toRow][3] = rook;
                if (rook != null) rook.hasMoved = true;
            }
        }

        if (moving != null && moving.type == Piece.Type.PAWN && Math.abs(m.toRow - m.fromRow) == 2) {
            enPassantRow = (m.fromRow + m.toRow) / 2;
            enPassantCol = m.fromCol;
        }

        if (moving != null && moving.type == Piece.Type.PAWN && m.promotionType != null) {
            moving = new Piece(m.promotionType, moving.isWhite);
        }

        grid[m.toRow][m.toCol] = moving;
        if (moving != null) {
            moving.hasMoved = true;
        }
    }

    /**
     * Increments the occurrence count for the current position key.
     */
    private void recordCurrentPosition() {
        String key = buildPositionKey();
        positionCounts.put(key, positionCounts.getOrDefault(key, 0) + 1);
    }

    /**
     * Checks whether the side to move currently has a legal en passant capture available.
     */
    private boolean hasLegalEnPassantCapture() {
        if (enPassantRow == -1 || enPassantCol == -1) return false;
        for (int r = 0; r < SIZE; r++) {
            for (int c = 0; c < SIZE; c++) {
                Piece p = grid[r][c];
                if (p != null && p.type == Piece.Type.PAWN && p.isWhite == whiteToMove) {
                    for (Move m : getLegalMovesForPiece(r, c)) {
                        if (m.isEnPassant) return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Builds a FEN-like position key incorporating piece placement, turn, castling rights, and en passant.
     */
    private String buildPositionKey() {
        StringBuilder sb = new StringBuilder();
        for (int r = 0; r < SIZE; r++) {
            for (int c = 0; c < SIZE; c++) {
                Piece p = grid[r][c];
                if (p == null) {
                    sb.append('.');
                } else {
                    char ch = switch (p.type) {
                        case KING -> 'K';
                        case QUEEN -> 'Q';
                        case ROOK -> 'R';
                        case BISHOP -> 'B';
                        case KNIGHT -> 'N';
                        case PAWN -> 'P';
                    };
                    sb.append(p.isWhite ? ch : Character.toLowerCase(ch));
                }
            }
            sb.append('/');
        }
        sb.append(whiteToMove ? 'w' : 'b').append(' ');
        sb.append(canCastle(7, 4, 7) ? "K" : "");
        sb.append(canCastle(7, 4, 0) ? "Q" : "");
        sb.append(canCastle(0, 4, 7) ? "k" : "");
        sb.append(canCastle(0, 4, 0) ? "q" : "");

        // Under FIDE repetition rules, en passant availability only counts as a distinguishing
        // right if a legal en passant capture can actually be executed in that position.
        if (hasLegalEnPassantCapture()) {
            sb.append(' ').append(enPassantRow).append(',').append(enPassantCol);
        } else {
            sb.append(" -");
        }
        return sb.toString();
    }

    /**
     * Checks whether the king and rook on the given row have both remained unmoved.
     */
    private boolean canCastle(int row, int kingCol, int rookCol) {
        Piece king = grid[row][kingCol];
        Piece rook = grid[row][rookCol];
        return king != null && king.type == Piece.Type.KING && !king.hasMoved
            && rook != null && rook.type == Piece.Type.ROOK && !rook.hasMoved;
    }

    /**
     * Returns how many times the current board position has occurred in the game.
     *
     * @return occurrence count of the current position
     */
    public int getCurrentPositionCount() {
        return positionCounts.getOrDefault(buildPositionKey(), 0);
    }

    /**
     * Returns the current half-move clock used to evaluate the 50-move rule.
     *
     * @return number of half-moves since the last pawn move or capture
     */
    public int getHalfMoveClock() {
        return halfMoveClock;
    }

    /**
     * Checks whether threefold repetition has been reached on the current position.
     *
     * @return true if the current position has appeared at least three times
     */
    public boolean canClaimThreefoldRepetition() {
        return getCurrentPositionCount() >= 3;
    }

    /**
     * Checks whether the 50-move rule threshold (100 half-moves) has been reached.
     *
     * @return true if at least 100 half-moves have occurred without a pawn move or capture
     */
    public boolean canClaimFiftyMoveRule() {
        return halfMoveClock >= 100;
    }

    /**
     * Marks the game as drawn and records the reason for the draw.
     *
     * @param reason human-readable explanation of why the game was drawn
     */
    public void claimDraw(String reason) {
        this.drawClaimed = true;
        this.drawReason = reason;
    }

    /**
     * Records a resignation by the given side, ending the game in favor of the opponent.
     *
     * @param resigningWhite true if White resigns, false if Black resigns
     */
    public void resign(boolean resigningWhite) {
        if (drawClaimed || resigned) return;
        this.resigned = true;
        this.whiteResigned = resigningWhite;
        this.forcedResultToken = resigningWhite ? "0-1" : "1-0";
    }

    /**
     * Returns whether the game ended by resignation.
     *
     * @return true if either side has resigned
     */
    public boolean isResigned() {
        return resigned;
    }

    /**
     * Returns a human-readable summary of the current game or turn state.
     *
     * @return current status string for display
     */
    public String getGameStatus() {
        if (drawClaimed) {
            return "Draw by " + drawReason + ".";
        }
        if (resigned) {
            return (whiteResigned ? "White" : "Black") + " resigns. "
                + (whiteResigned ? "Black" : "White") + " wins ("
                + (whiteResigned ? "0-1" : "1-0") + ").";
        }
        if ("1-0".equals(forcedResultToken)) {
            return "White wins (1-0).";
        }
        if ("0-1".equals(forcedResultToken)) {
            return "Black wins (0-1).";
        }

        boolean sideToMove = whiteToMove;
        boolean inCheck = isKingInCheck(sideToMove);
        boolean hasMoves = hasAnyLegalMove(sideToMove);

        if (!hasMoves && inCheck) {
            return (sideToMove ? "Black" : "White") + " wins by checkmate!";
        }
        if (!hasMoves) {
            return "Draw by stalemate.";
        }
        if (isInsufficientMaterial()) {
            return "Draw by insufficient material.";
        }
        String turn = sideToMove ? "White" : "Black";
        return inCheck ? turn + " to move (CHECK)" : turn + " to move";
    }

    /**
     * Checks whether neither side has enough remaining material to force checkmate.
     *
     * @return true if the position is a dead draw by insufficient material
     */
    public boolean isInsufficientMaterial() {
        List<Piece> minorPieces = new ArrayList<>();
        int whiteBishopColor = -1;
        int blackBishopColor = -1;
        int whiteBishops = 0;
        int blackBishops = 0;
        int whiteKnights = 0;
        int blackKnights = 0;

        for (int r = 0; r < SIZE; r++) {
            for (int c = 0; c < SIZE; c++) {
                Piece p = grid[r][c];
                if (p == null || p.type == Piece.Type.KING) continue;
                // Pawns can promote and rooks or queens can deliver mate even alone against a lone king.
                if (p.type == Piece.Type.PAWN || p.type == Piece.Type.ROOK || p.type == Piece.Type.QUEEN) {
                    return false;
                }
                minorPieces.add(p);
                if (p.type == Piece.Type.BISHOP) {
                    int squareColor = (r + c) % 2;
                    if (p.isWhite) {
                        whiteBishops++;
                        whiteBishopColor = squareColor;
                    } else {
                        blackBishops++;
                        blackBishopColor = squareColor;
                    }
                } else if (p.type == Piece.Type.KNIGHT) {
                    if (p.isWhite) whiteKnights++;
                    else blackKnights++;
                }
            }
        }

        if (minorPieces.isEmpty()) return true;
        if (minorPieces.size() == 1) return true;
        // Opposite-color bishops can still coordinate to force checkmate, whereas same-color bishops cannot.
        if (whiteBishops == 1 && blackBishops == 1 && whiteKnights == 0 && blackKnights == 0) {
            return whiteBishopColor == blackBishopColor;
        }
        return false;
    }
}

