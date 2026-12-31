package ChessGameApp;
/**
 * Description: This class represents a move from a starting square to a destination square, including flags for special FIDE rules.
 * Keeping move details and special flags together makes it clean to pass candidate moves between rule checks and the GUI.
 * 
 * Date: Dec 21 2026
 * 
 * @author Stanley Weng
 */
public class Move {

    /** Starting row index on the 8x8 grid, where row 0 is rank 8 and row 7 is rank 1. */
    public final int fromRow;

    /** Starting column index on the 8x8 grid, where column 0 is file a and column 7 is file h. */
    public final int fromCol;

    /** Destination row index where the moving piece lands. */
    public final int toRow;

    /** Destination column index where the moving piece lands. */
    public final int toCol;

    /** True when the king moves two squares toward a rook as part of king-side or queen-side castling. */
    public final boolean isCastling;

    /** True when a pawn captures an opponent pawn that just jumped two squares past it. */
    public final boolean isEnPassant;

    /** The piece type a pawn promotes into when reaching the last rank, or null for normal moves. */
    public final Piece.Type promotionType;

    /**
     * Creates a standard move with no special rule flags and no pawn promotion.
     *
     * @param fromRow the starting row index
     * @param fromCol the starting column index
     * @param toRow   the destination row index
     * @param toCol   the destination column index
     */
    public Move(int fromRow, int fromCol, int toRow, int toCol) {
        this(fromRow, fromCol, toRow, toCol, false, false, null);
    }

    /**
     * Creates a move with full metadata for castling, en passant captures, and pawn promotion.
     *
     * @param fromRow       the starting row index
     * @param fromCol       the starting column index
     * @param toRow         the destination row index
     * @param toCol         the destination column index
     * @param isCastling    true if this move is a castling move
     * @param isEnPassant   true if this move captures a pawn via en passant
     * @param promotionType the chosen promotion piece type, or null if no promotion happens
     */
    public Move(int fromRow, int fromCol, int toRow, int toCol,
                boolean isCastling, boolean isEnPassant, Piece.Type promotionType) {
        this.fromRow = fromRow;
        this.fromCol = fromCol;
        this.toRow = toRow;
        this.toCol = toCol;
        this.isCastling = isCastling;
        this.isEnPassant = isEnPassant;
        this.promotionType = promotionType;
    }

    /**
     * Checks whether this move targets the specified row and column on the board.
     *
     * @param r the target row index
     * @param c the target column index
     * @return true if this move's destination matches the given square
     */
    public boolean sameDestination(int r, int c) {
        return toRow == r && toCol == c;
    }
}