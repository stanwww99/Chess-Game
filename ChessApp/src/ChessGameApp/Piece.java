package ChessGameApp;
/**
 * Date: Dec 21 2026
 * 
 * This class models a single chess piece on the board, storing its type, side, and movement flag.
 * Tracking whether a piece has moved is essential for FIDE castling rights and knowing when a pawn can still make its initial two-square advance.
 * 
 * @author Stanley Weng
 *
 */
public class Piece {

	/**
     * Standard FIDE chess piece types.
     * Using an enum prevents invalid piece strings and lets the compiler check switch cases.
     */
    public enum Type {
        /** The king, whose capture or inescapable attack (checkmate) ends the game. */
        KING,

        /** The queen, combining the movement of a rook and a bishop. */
        QUEEN,

        /** The rook, moving any number of squares horizontally or vertically. */
        ROOK,

        /** The bishop, moving any number of squares diagonally. */
        BISHOP,

        /** The knight, moving in an L-shape and able to jump over other pieces. */
        KNIGHT,

        /** The pawn, moving forward and capturing diagonally, with promotion on the back rank. */
        PAWN
    }

    /** Stores which piece type this object represents. */
    public final Type type;

    /** Stores whether this piece belongs to White (true) or Black (false). */
    public final boolean isWhite;

    /** Becomes true after this piece moves once, which matters for king and rook castling rules. */
    public boolean hasMoved;

    /**
     * Creates a new piece in its initial unmoved state.
     *
     * @param type    the piece type being created
     * @param isWhite true if the piece belongs to White, or false if it belongs to Black
     */
    public Piece(Type type, boolean isWhite) {
        this.type = type;
        this.isWhite = isWhite;
        this.hasMoved = false;
    }

    /**
     * Creates an independent clone of this piece so move simulations do not mutate real pieces.
     *
     * @return a new piece with the same type, color, and moved status
     */
    public Piece copy() {
        Piece p = new Piece(this.type, this.isWhite);
        p.hasMoved = this.hasMoved;
        return p;
    }

    /**
     * Returns the Unicode glyph for this piece so the Swing interface can render pieces with built-in fonts instead of external image files.
     *
     * @return the Unicode chess symbol matching this piece's color and type
     */
    public String getSymbol() {
        if (isWhite) {
            return switch (type) {
                case KING -> "\u2654";
                case QUEEN -> "\u2655";
                case ROOK -> "\u2656";
                case BISHOP -> "\u2657";
                case KNIGHT -> "\u2658";
                case PAWN -> "\u2659";
            };
        } else {
            return switch (type) {
                case KING -> "\u265A";
                case QUEEN -> "\u265B";
                case ROOK -> "\u265C";
                case BISHOP -> "\u265D";
                case KNIGHT -> "\u265E";
                case PAWN -> "\u265F";
            };
        }
    }
}