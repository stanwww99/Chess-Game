import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Core rules and game-state engine for an 8x8 FIDE-style chess game.
 *
 * Kept separate from the Swing UI so move legality, check/checkmate detection,
 * draw rules, PGN import/export, and ply replay can be tested and maintained cleanly.
 *
 * @author Stanley Weng
 * Date: Dec 21 2026
 */
public class ChessBoard {

    // Standard chess boards are always 8x8 (ranks 1..8, files a..h).
    public static final int SIZE = 8;

    /**
     * Summary returned after loading a PGN string into the board.
     *
     * @param loadedPlies number of half-moves successfully applied
     * @param stoppedEarly true if an unrecognized token halted parsing early
     * @param invalidToken first token that failed to match a legal move, or null if none
     */
    public record PgnLoadResult(int loadedPlies, boolean stoppedEarly, String invalidToken) { }

    // Row 0 is rank 8 (Black's back rank); row 7 is rank 1 (White's back rank).
    private Piece[][] grid = new Piece[SIZE][SIZE];

    // True when it is White's turn to move, false when Black's turn.
    public boolean whiteToMove = true;

    // Target square for an en passant capture on the immediately following ply (-1 if inactive).
    private int enPassantRow = -1;
    private int enPassantCol = -1;

    // Counts half-moves since the last pawn push or capture; 100 half-moves = 50-move rule.
    private int halfMoveClock = 0;

    // Maps canonical board position keys to how many times each position has occurred (for threefold repetition).
    private Map<String, Integer> positionCounts = new HashMap<>();

    // Parallel histories: moveHistory stores SAN strings for display/PGN, playedMoves stores Move objects for replay.
    private List<String> moveHistory = new ArrayList<>();
    private List<Move> playedMoves = new ArrayList<>();

    private boolean drawClaimed = false;
    private String drawReason = "";

    /**
     * Initializes a new board in the standard starting position.
     */
    public ChessBoard() {
        setupBoard();
    }

    /**
     * Private copy constructor used by copy() to build an isolated board snapshot.
     *
     * Deep-clones pieces, maps, and lists so speculative move simulations never mutate live state.
     *
     * @param grid 8x8 piece grid to clone
     * @param whiteToMove true if White moves next, false if Black moves next
     * @param epRow en passant target row index, or -1 if inactive
     * @param epCol en passant target column index, or -1 if inactive
     * @param halfMoveClock half-moves since last pawn move or capture
     * @param positionCounts occurrence counts for board positions
     * @param moveHistory SAN move strings in chronological order
     * @param playedMoves executed Move objects in chronological order
     * @param drawClaimed true if a draw was claimed/agreed
     * @param drawReason description of why the draw occurred
     */
    private ChessBoard(Piece[][] grid, boolean whiteToMove, int epRow, int epCol,
                       int halfMoveClock, Map<String, Integer> positionCounts,
                       List<String> moveHistory, List<Move> playedMoves,
                       boolean drawClaimed, String drawReason) {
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
    }

    /**
     * Returns a deep copy of this board so callers can test moves or simulate positions safely.
     *
     * @return independent clone of the current board state
     */
    public ChessBoard copy() {
        return new ChessBoard(
            grid, whiteToMove, enPassantRow, enPassantCol,
            halfMoveClock, positionCounts, moveHistory, playedMoves,
            drawClaimed, drawReason
        );
    }

    /**
     * Resets the board to the starting position and clears all clocks, move history, and draw flags.
     */
    public void setupBoard() {
        grid = new Piece[SIZE][SIZE];
        whiteToMove = true;
        enPassantRow = -1;
        enPassantCol = -1;
        halfMoveClock = 0;
        drawClaimed = false;
        drawReason = "";
        positionCounts = new HashMap<>();
        moveHistory = new ArrayList<>();
        playedMoves = new ArrayList<>();

        Piece.Type[] backRank = {
            Piece.Type.ROOK, Piece.Type.KNIGHT, Piece.Type.BISHOP, Piece.Type.QUEEN,
            Piece.Type.KING, Piece.Type.BISHOP, Piece.Type.KNIGHT, Piece.Type.ROOK
        };

        // Place Black on ranks 8 (row 0) and 7 (row 1), and White on ranks 2 (row 6) and 1 (row 7).
        for (int c = 0; c < SIZE; c++) {
            grid[0][c] = new Piece(backRank[c], false);
            grid[1][c] = new Piece(Piece.Type.PAWN, false);
            grid[6][c] = new Piece(Piece.Type.PAWN, true);
            grid[7][c] = new Piece(backRank[c], true);
        }

        // Record the opening position as occurrence #1 for threefold repetition tracking.
        recordCurrentPosition();
    }

    /**
     * Replays a game from the start up to a given ply count and returns the resulting board.
     *
     * Clamps plyCount to [0, playedMoves.size()] and replays from a fresh board so history
     * inspection never alters the live game.
     *
     * @param plyCount number of half-moves to replay from the starting position
     * @return board snapshot after replaying clamped plies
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
     * Returns the number of half-moves (plies) recorded so far.
     *
     * @return total recorded plies
     */
    public int getTotalMoves() {
        return moveHistory.size();
    }

    /**
     * Returns an unmodifiable view of recorded SAN move strings in chronological order.
     *
     * @return read-only list of move notations
     */
    public List<String> getMoveHistory() {
        return Collections.unmodifiableList(moveHistory);
    }

    /**
     * Formats recorded half-moves into numbered full-move lines (e.g., "1. e4 e5\n2. Nf3 Nc6").
     *
     * @return formatted move list, or "" if no moves have been played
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
     * Returns the formatted move list with the PGN result token appended if the game has ended.
     *
     * @return PGN move text string
     */
    public String getPgnMoveText() {
        String base = getFormattedMoveList();
        String result = getPgnResultToken();
        if (base.isEmpty()) {
            return result.isEmpty() ? "" : result;
        }
        return result.isEmpty() ? base : base + " " + result;
    }

    /**
     * Determines the PGN result token ("1-0", "0-1", or "1/2-1/2") if the game is finished,
     * or "" if the game is still in progress.
     *
     * @return PGN result string or empty string
     */
    public String getPgnResultToken() {
        if (drawClaimed) {
            return "1/2-1/2";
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
     * Returns White's FIDE score (1.0 win, 0.5 draw, 0.0 loss or unfinished).
     *
     * @return White's FIDE points
     */
    public double getWhiteScore() {
        String token = getPgnResultToken();
        if ("1-0".equals(token)) return 1.0;
        if ("1/2-1/2".equals(token)) return 0.5;
        return 0.0;
    }

    /**
     * Returns Black's FIDE score (1.0 win, 0.5 draw, 0.0 loss or unfinished).
     *
     * @return Black's FIDE points
     */
    public double getBlackScore() {
        String token = getPgnResultToken();
        if ("0-1".equals(token)) return 1.0;
        if ("1/2-1/2".equals(token)) return 0.5;
        return 0.0;
    }

    /**
     * Formats the current FIDE score as "White - Black" (e.g., "1 - 0", "0.5 - 0.5", "0 - 0").
     *
     * @return formatted FIDE score string
     */
    public String getFormattedFideScore() {
        return formatFidePoints(getWhiteScore()) + " - " + formatFidePoints(getBlackScore());
    }

    /**
     * Formats FIDE points cleanly without unnecessary trailing zeros.
     *
     * @param points numeric FIDE score (0.0, 0.5, or 1.0)
     * @return "1", "0.5", or "0"
     */
    private String formatFidePoints(double points) {
        if (Math.abs(points - 1.0) < 1e-6) return "1";
        if (Math.abs(points - 0.5) < 1e-6) return "0.5";
        return "0";
    }

    /**
     * Generates a complete PGN document with Seven Tag Roster headers and move text.
     *
     * Uses "*" as the PGN result when a game is still ongoing, even if getPgnResultToken() is "".
     *
     * @param event event header value
     * @param site site/app header value
     * @param date date header in YYYY.MM.DD format
     * @param white White player label
     * @param black Black player label
     * @return complete PGN document text
     */
    public String toPgnDocument(String event, String site, String date, String white, String black) {
        String resultToken = getPgnResultToken();
        String pgnResult = resultToken.isEmpty() ? "*" : resultToken;

        StringBuilder sb = new StringBuilder();
        sb.append("[Event \"").append(escapePgnTag(event, "Casual Game")).append("\"]\n");
        sb.append("[Site \"").append(escapePgnTag(site, "Local")).append("\"]\n");
        sb.append("[Date \"").append(escapePgnTag(date, "????.??.??")).append("\"]\n");
        sb.append("[Round \"-\"]\n");
        sb.append("[White \"").append(escapePgnTag(white, "White")).append("\"]\n");
        sb.append("[Black \"").append(escapePgnTag(black, "Black")).append("\"]\n");
        sb.append("[Result \"").append(pgnResult).append("\"]\n\n");

        String moveText = getPgnMoveText();
        if (!moveText.isEmpty()) {
            sb.append(moveText);
            if (resultToken.isEmpty()) {
                sb.append(" ").append(pgnResult);
            }
            sb.append("\n");
        } else {
            sb.append(pgnResult).append("\n");
        }
        return sb.toString();
    }

    /**
     * Escapes backslashes and quotes inside PGN header values, falling back if blank.
     *
     * @param value raw header string
     * @param fallback default string when value is null or whitespace-only
     * @return safe PGN header tag content
     */
    private String escapePgnTag(String value, String fallback) {
        if (value == null || value.trim().isEmpty()) {
            return fallback;
        }
        return value.trim()
            .replace("\\", "\\\\")
            .replace("\"", "\\\"");
    }

    /**
     * Strips parenthesized move variations, handling arbitrarily nested parentheses with a depth counter.
     *
     * @param input PGN text after header/brace-comment stripping
     * @return text with balanced (...) variations removed
     */
    private String stripNestedParentheses(String input) {
        StringBuilder out = new StringBuilder(input.length());
        int depth = 0;
        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);
            if (ch == '(') {
                depth++;
                // Insert a space when entering a top-level variation so adjacent tokens don't merge.
                if (depth == 1) {
                    out.append(' ');
                }
            } else if (ch == ')') {
                if (depth > 0) {
                    depth--;
                }
            } else if (depth == 0) {
                out.append(ch);
            }
        }
        return out.toString();
    }

    /**
     * Loads a PGN game by resetting the board and replaying each SAN token sequentially.
     *
     * Stops immediately on the first token that does not match a legal move on the current board,
     * returning how many plies were successfully loaded before the failure.
     *
     * @param pgnText raw PGN text to parse
     * @return PgnLoadResult containing loaded ply count and any invalid token
     */
    public PgnLoadResult loadPgnMoves(String pgnText) {
        setupBoard();
        if (pgnText == null || pgnText.isBlank()) {
            return new PgnLoadResult(0, false, null);
        }

        // Clean out metadata tags, {...} comments, (...) variations, and $NAG annotations first.
        String withoutTags = pgnText.replaceAll("(?m)^\\[[^\\]]*\\]\\s*", " ");
        String withoutComments = withoutTags.replaceAll("\\{[^}]*\\}", " ");
        String withoutVariations = stripNestedParentheses(withoutComments);
        String cleaned = withoutVariations
            .replaceAll("\\$\\d+", " ")
            .trim();

        int loadedCount = 0;
        for (String rawToken : cleaned.split("\\s+")) {
            String token = rawToken.trim();
            if (token.isEmpty()) continue;
            if (token.matches("\\d+\\.+") || "1-0".equals(token) || "0-1".equals(token)
                || "1/2-1/2".equals(token) || "*".equals(token)) {
                continue;
            }

            // Handle compact PGNs where a move number directly prefixes a move (e.g., "1.e4" -> "e4").
            token = token.replaceFirst("^\\d+\\.+", "");
            if (token.isEmpty()) continue;

            Move matched = findLegalMoveForSan(token);
            if (matched == null) {
                return new PgnLoadResult(loadedCount, true, token);
            }
            makeMove(matched);
            loadedCount++;
        }
        return new PgnLoadResult(loadedCount, false, null);
    }

    /**
     * Normalizes SAN tokens for flexible matching: strips whitespace and trailing +, #, !, ? suffixes,
     * and standardizes zero/letter castling notation to "O-O" / "O-O-O".
     *
     * @param san raw SAN token
     * @return normalized SAN token
     */
    private String normalizeSan(String san) {
        String trimmed = san.trim().replaceAll("\\s+", "").replaceAll("[+#!?]+$", "");
        if ("0-0".equalsIgnoreCase(trimmed) || "o-o".equalsIgnoreCase(trimmed)) {
            return "O-O";
        }
        if ("0-0-0".equalsIgnoreCase(trimmed) || "o-o-o".equalsIgnoreCase(trimmed)) {
            return "O-O-O";
        }
        return trimmed;
    }

    /**
     * Matches a SAN token against all legal moves for the side to move on the current board.
     *
     * @param san SAN move string from PGN
     * @return matching legal Move, or null if no legal move produces that SAN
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

        for (Move candidate : candidates) {
            String candidateSan = normalizeSan(formatMoveNotation(candidate));
            if (candidateSan.equals(normalized)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * Converts (row, col) grid coordinates to algebraic notation (e.g., (6, 4) -> "e2").
     *
     * @param r row index (0..7, top to bottom)
     * @param c column index (0..7, left to right)
     * @return algebraic square name like "e4"
     */
    private String toSquareName(int r, int c) {
        char file = (char) ('a' + c);
        int rank = SIZE - r;
        return "" + file + rank;
    }

    /**
     * Formats a legal move in Standard Algebraic Notation (SAN) before applying it to the live board.
     *
     * Includes castling, captures, pawn file disambiguation on captures, promotion piece letters,
     * piece disambiguation, and check ('+') / checkmate ('#') indicators.
     *
     * @param m move to format
     * @return SAN representation of m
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

        // Test the resulting position on a clone so we can append '+' or '#' accurately.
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
     * Computes SAN disambiguation (file, rank, or both) when multiple same-colored pieces of the
     * same type can legally move to targetMove's destination square.
     *
     * @param targetMove move being formatted
     * @param moving piece making the move
     * @return "", file letter, rank number, or file+rank string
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

        if (ambiguousSources.isEmpty()) {
            return "";
        }

        boolean sameFileExists = false;
        boolean sameRankExists = false;
        for (Move other : ambiguousSources) {
            if (other.fromCol == targetMove.fromCol) sameFileExists = true;
            if (other.fromRow == targetMove.fromRow) sameRankExists = true;
        }

        char fromFile = (char) ('a' + targetMove.fromCol);
        int fromRank = SIZE - targetMove.fromRow;

        // Per FIDE/SAN rules: prefer file if files differ; otherwise rank if ranks differ; else both.
        if (!sameFileExists) {
            return String.valueOf(fromFile);
        }
        if (!sameRankExists) {
            return String.valueOf(fromRank);
        }
        return "" + fromFile + fromRank;
    }

    /**
     * Converts a Piece.Type into its standard English SAN letter.
     *
     * @param type piece type
     * @return 'K', 'Q', 'R', 'B', 'N', or 'P'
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
     * Safely retrieves the Piece at (r, c), returning null if out of bounds or empty.
     *
     * @param r row index
     * @param c column index
     * @return Piece at (r, c) or null
     */
    public Piece getPiece(int r, int c) {
        if (!inBounds(r, c)) return null;
        return grid[r][c];
    }

    /**
     * Checks whether (r, c) lies within the 8x8 board bounds.
     *
     * @param r row index
     * @param c column index
     * @return true if 0 <= r < SIZE and 0 <= c < SIZE
     */
    public boolean inBounds(int r, int c) {
        return r >= 0 && r < SIZE && c >= 0 && c < SIZE;
    }

    /**
     * Returns all legal moves for the piece at (r, c) whose turn is active.
     *
     * Filters out pseudo-legal moves that would leave the moving side's own king in check.
     *
     * @param r piece row index
     * @param c piece column index
     * @return list of legal moves for that piece (empty if none or wrong turn)
     */
    public List<Move> getLegalMovesForPiece(int r, int c) {
        List<Move> legal = new ArrayList<>();
        Piece p = getPiece(r, c);
        if (p == null || p.isWhite != whiteToMove) return legal;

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
     * Checks whether the given side has at least one legal move in the current position.
     *
     * Used to distinguish checkmate from stalemate when the side to move has no legal moves.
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
     * Checks whether the specified color's king is currently under attack.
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
     * Checks whether any piece of color {@code byWhite} attacks square (targetR, targetC).
     *
     * @param targetR target row index
     * @param targetC target column index
     * @param byWhite true for White attackers, false for Black attackers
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
     * Checks geometric attack reach from (r, c) to (tr, tc) for piece {@code p}.
     *
     * Note: Used for check/castling attack detection rather than general pawn forward steps,
     * because pawns attack diagonally forward by 1 square.
     *
     * @param r attacker row index
     * @param c attacker column index
     * @param p attacking piece
     * @param tr target row index
     * @param tc target column index
     * @return true if p attacks (tr, tc)
     */
    private boolean attacksSquare(int r, int c, Piece p, int tr, int tc) {
        return switch (p.type) {
            case PAWN -> {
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
     * Walks outward along ray directions until hitting (tr, tc), an intervening piece, or the edge.
     *
     * @param r start row index
     * @param c start column index
     * @param tr target row index
     * @param tc target column index
     * @param dirs array of (dr, dc) direction vectors
     * @return true if an unobstructed ray reaches (tr, tc)
     */
    private boolean rayAttacks(int r, int c, int tr, int tc, int[][] dirs) {
        for (int[] d : dirs) {
            int nr = r + d[0];
            int nc = c + d[1];
            while (inBounds(nr, nc)) {
                if (nr == tr && nc == tc) return true;
                if (grid[nr][nc] != null) break;
                nr += d[0];
                nc += d[1];
            }
        }
        return false;
    }

    /**
     * Generates pseudo-legal moves (ignoring self-check) for piece {@code p} at (r, c).
     *
     * @param r piece row index
     * @param c piece column index
     * @param p piece at (r, c)
     * @return list of candidate moves before check filtering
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
     * Generates forward pushes, double-step opening pushes, diagonal captures, en passant,
     * and promotion moves for a pawn at (r, c).
     *
     * @param r pawn row index
     * @param c pawn column index
     * @param p pawn piece
     * @param moves output list of moves
     */
    private void addPawnMoves(int r, int c, Piece p, List<Move> moves) {
        // White moves up the board (-1 row index); Black moves down (+1 row index).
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
     * Adds either a normal pawn move or all four promotion variants if the destination is promoRow.
     *
     * @param r origin row
     * @param c origin column
     * @param tr destination row
     * @param tc destination column
     * @param promoRow last-rank row index for this pawn's color
     * @param moves output list of moves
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
     * Generates single-step moves (king/knight) to empty squares or squares with enemy pieces.
     *
     * @param r piece row index
     * @param c piece column index
     * @param p moving piece
     * @param moves output list of moves
     * @param offsets list of (dr, dc) step offsets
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
     * Generates sliding moves along rays for rooks, bishops, and queens, stopping at blockers.
     *
     * @param r piece row index
     * @param c piece column index
     * @param p sliding piece
     * @param moves output list of moves
     * @param dirs list of (dr, dc) sliding directions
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
     * Adds legal-pattern castling moves (O-O to col 6, O-O-O to col 2) when unmoved, not in check,
     * path squares are empty, and neither the king's starting/transit nor destination square is attacked.
     *
     * @param r king row index
     * @param c king column index
     * @param king king piece
     * @param moves output list of moves
     */
    private void addCastlingMoves(int r, int c, Piece king, List<Move> moves) {
        if (king.hasMoved || c != 4) return;
        int homeRow = king.isWhite ? 7 : 0;
        if (r != homeRow) return;
        if (isKingInCheck(king.isWhite)) return;

        // King-side castling (h-file rook at col 7 -> king lands on g-file col 6, rook on f-file col 5).
        Piece kingRook = grid[homeRow][7];
        if (kingRook != null && kingRook.type == Piece.Type.ROOK && !kingRook.hasMoved) {
            if (grid[homeRow][5] == null && grid[homeRow][6] == null) {
                if (!isSquareAttacked(homeRow, 5, !king.isWhite)
                    && !isSquareAttacked(homeRow, 6, !king.isWhite)) {
                    moves.add(new Move(r, c, homeRow, 6, true, false, null));
                }
            }
        }

        // Queen-side castling (a-file rook at col 0 -> king lands on c-file col 2, rook on d-file col 3).
        Piece queenRook = grid[homeRow][0];
        if (queenRook != null && queenRook.type == Piece.Type.ROOK && !queenRook.hasMoved) {
            if (grid[homeRow][1] == null && grid[homeRow][2] == null && grid[homeRow][3] == null) {
                if (!isSquareAttacked(homeRow, 3, !king.isWhite)
                    && !isSquareAttacked(homeRow, 2, !king.isWhite)) {
                    moves.add(new Move(r, c, homeRow, 2, true, false, null));
                }
            }
        }
    }

    /**
     * Commits a move to the live board, records SAN and Move history, updates the 50-move clock,
     * toggles the turn, and records the new position for threefold repetition.
     *
     * @param m move to execute
     */
    public void makeMove(Move m) {
        // Format SAN while the board is still in the pre-move state.
        String notation = formatMoveNotation(m);
        Piece moving = grid[m.fromRow][m.fromCol];
        Piece target = grid[m.toRow][m.toCol];
        boolean isPawnMove = (moving != null && moving.type == Piece.Type.PAWN);
        boolean isCapture = (target != null) || m.isEnPassant;

        applyMoveInternal(m);
        playedMoves.add(m);
        moveHistory.add(notation);
        whiteToMove = !whiteToMove;

        // FIDE 50-move rule: half-move clock resets on any pawn move or capture.
        if (isPawnMove || isCapture) {
            halfMoveClock = 0;
        } else {
            halfMoveClock++;
        }

        recordCurrentPosition();
    }

    /**
     * Low-level board mutation for a move: updates piece positions, en passant capture/target,
     * castling rook movement, pawn promotion, and {@code hasMoved} flags.
     *
     * Does not flip {@code whiteToMove} or update {@code halfMoveClock} or repetition history.
     *
     * @param m move to apply to the grid
     */
    private void applyMoveInternal(Move m) {
        Piece moving = grid[m.fromRow][m.fromCol];
        grid[m.fromRow][m.fromCol] = null;

        // En passant availability lasts for at most one half-move right after a double pawn push.
        enPassantRow = -1;
        enPassantCol = -1;

        // In en passant, the captured pawn sits on the moving pawn's starting rank and destination file.
        if (m.isEnPassant) {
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
     * Increments the occurrence counter for the current canonical board position.
     */
    private void recordCurrentPosition() {
        String key = buildPositionKey();
        positionCounts.put(key, positionCounts.getOrDefault(key, 0) + 1);
    }

    /**
     * Checks whether the side to move has at least one legal en passant capture available.
     *
     * Including en passant in the position key only when legally playable avoids false repetition
     * matches when a pawn is pinned or otherwise unable to capture en passant.
     *
     * @return true if a legal en passant capture exists
     */
    private boolean hasLegalEnPassantCapture() {
        if (enPassantRow == -1 || enPassantCol == -1) return false;
        for (int r = 0; r < SIZE; r++) {
            for (int c = 0; c < SIZE; c++) {
                Piece p = grid[r][c];
                if (p != null && p.type == Piece.Type.PAWN && p.isWhite == whiteToMove) {
                    for (Move m : getLegalMovesForPiece(r, c)) {
                        if (m.isEnPassant) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    /**
     * Builds a canonical position signature covering piece placement, active turn, castling rights,
     * and legally available en passant captures for threefold repetition detection.
     *
     * @return position key string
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

        if (hasLegalEnPassantCapture()) {
            sb.append(' ').append(enPassantRow).append(',').append(enPassantCol);
        } else {
            sb.append(" -");
        }
        return sb.toString();
    }

    /**
     * Checks whether the king at (row, kingCol) and rook at (row, rookCol) are both unmoved.
     *
     * @param row back-rank row index (0 or 7)
     * @param kingCol king column index (usually 4)
     * @param rookCol rook column index (0 or 7)
     * @return true if both pieces exist, have matching types, and have not moved
     */
    private boolean canCastle(int row, int kingCol, int rookCol) {
        Piece king = grid[row][kingCol];
        Piece rook = grid[row][rookCol];
        return king != null && king.type == Piece.Type.KING && !king.hasMoved
            && rook != null && rook.type == Piece.Type.ROOK && !rook.hasMoved;
    }

    /**
     * Returns how many times the current board position has been reached so far.
     *
     * @return occurrence count for the current position
     */
    public int getCurrentPositionCount() {
        return positionCounts.getOrDefault(buildPositionKey(), 0);
    }

    /**
     * Returns the current half-move clock (plies since last pawn move or capture).
     *
     * @return current half-move clock value
     */
    public int getHalfMoveClock() {
        return halfMoveClock;
    }

    /**
     * Returns true if the current position has occurred at least 3 times (threefold repetition).
     *
     * @return true if threefold repetition draw is claimable
     */
    public boolean canClaimThreefoldRepetition() {
        return getCurrentPositionCount() >= 3;
    }

    /**
     * Returns true if at least 100 half-moves (50 full moves) have occurred without a pawn move
     * or capture.
     *
     * @return true if 50-move rule draw is claimable
     */
    public boolean canClaimFiftyMoveRule() {
        return halfMoveClock >= 100;
    }

    /**
     * Marks the game as drawn and records the reason (e.g., "mutual agreement", "threefold repetition").
     *
     * @param reason human-readable draw reason
     */
    public void claimDraw(String reason) {
        this.drawClaimed = true;
        this.drawReason = reason;
    }

    /**
     * Returns a human-readable status string describing the game outcome or active turn.
     *
     * @return status message for display in the UI
     */
    public String getGameStatus() {
        if (drawClaimed) {
            return "Draw by " + drawReason + ".";
        }

        boolean sideToMove = whiteToMove;
        boolean inCheck = isKingInCheck(sideToMove);
        boolean hasMoves = hasAnyLegalMove(sideToMove);

        if (!hasMoves && inCheck) {
            return (sideToMove ? "Black" : "White") + " wins by checkmate!";
        }
        if (!hasMoves) {
            return "Draw by stalemate."; //Follows FIDE rules
        }
        if (isInsufficientMaterial()) {
            return "Draw by insufficient material.";
        }
        String turn = sideToMove ? "White" : "Black";
        return inCheck ? turn + " to move (CHECK)" : turn + " to move";
    }

    /**
     * Checks dead-position / insufficient-material draws where neither side can force checkmate:
     * K vs K, K+B vs K, K+N vs K, or K+B vs K+B with same-colored bishops.
     *
     * Any pawn, rook, or queen immediately returns false because promotion/mating paths exist.
     *
     * @return true if material is insufficient for checkmate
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
                if (p == null || p.type == Piece.Type.KING) {
                    continue;
                }
                if (p.type == Piece.Type.PAWN || p.type == Piece.Type.ROOK || p.type == Piece.Type.QUEEN) {
                    return false;
                }
                minorPieces.add(p);
                if (p.type == Piece.Type.BISHOP) {
                    // (r + c) % 2 gives a consistent square parity across the whole board.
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

        // K vs K
        if (minorPieces.isEmpty()) {
            return true;
        }
        // K+B vs K or K+N vs K
        if (minorPieces.size() == 1) {
            return true;
        }
        // K+B vs K+B with both bishops on same-colored squares
        if (whiteBishops == 1 && blackBishops == 1 && whiteKnights == 0 && blackKnights == 0) {
            return whiteBishopColor == blackBishopColor;
        }
        return false;
    }
}
