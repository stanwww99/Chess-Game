import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;

/**
 * Date: Dec 21 2026
 * 
 * Description: Entry-point class that provides a launcher screen and separate, independent
 * screens for Game Mode and Analysis Mode. Returning to the menu preserves each
 * mode's own board state independently.
 *
 * @author Stanley Weng
 * 
 */
public class Main {

	/** CardLayout key identifying the main launcher menu screen. */
    private static final String CARD_LAUNCHER = "launcher";

    /** CardLayout key identifying the live gameplay screen. */
    private static final String CARD_GAME = "game";

    /** CardLayout key identifying the move-replay and variation-tree analysis screen. */
    private static final String CARD_ANALYSIS = "analysis";

    /** Initial windowed size used before maximizing or entering full-screen mode. */
    private static final Dimension DEFAULT_WINDOW_SIZE = new Dimension(1140, 760);

    /** Minimum allowed frame dimensions to keep controls usable when resized. */
    private static final Dimension MIN_WINDOW_SIZE = new Dimension(640, 480);

    /**
     * Launches the Swing chess application on the Event Dispatch Thread.
     *
     * @param args command-line arguments (unused)
     */
    @SuppressWarnings("unused")
    public static void main(String[] args) {
        // Defer Swing component creation and window display to the Event Dispatch Thread
        // so all UI construction and state updates follow Swing's single-thread model.
        SwingUtilities.invokeLater(() -> {
            JFrame frame = new JFrame("FIDE Chess App");
            frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            frame.setMinimumSize(MIN_WINDOW_SIZE);

            // CardLayout lets the launcher swap screens in place without recreating panels
            // or losing in-progress games and move histories when returning to the menu.
            CardLayout cardLayout = new CardLayout();
            JPanel rootPanel = new JPanel(cardLayout);

            // Each mode gets its own status label so switching screens never clobbers
            // the other mode's turn indicator, result token, or FIDE score summary.
            JLabel gameStatusLabel = new JLabel("White to move | Score (W-B): 0 - 0", SwingConstants.CENTER);
            gameStatusLabel.setFont(new Font("SansSerif", Font.BOLD, 16));
            gameStatusLabel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

            JLabel analysisStatusLabel = new JLabel("White to move | Live Result: * | Score (W-B): 0 - 0", SwingConstants.CENTER);
            analysisStatusLabel.setFont(new Font("SansSerif", Font.BOLD, 16));
            analysisStatusLabel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

            // Keep Game Mode and Analysis Mode backed by separate ChessPanel instances so
            // live play and PGN/ply exploration remain isolated from one another.
            ChessPanel gamePanel = new ChessPanel(ChessPanel.Mode.GAME, gameStatusLabel);
            ChessPanel analysisPanel = new ChessPanel(ChessPanel.Mode.ANALYSIS, analysisStatusLabel);

            // Separate button instances are required because a single JButton cannot simultaneously
            // live in multiple Swing container hierarchies across the launcher, game, and analysis cards.
            JButton gameFullScreenButton = new JButton("Full Screen");
            gameFullScreenButton.setToolTipText("Toggle Full Screen (F11)");

            JButton analysisFullScreenButton = new JButton("Full Screen");
            analysisFullScreenButton.setToolTipText("Toggle Full Screen (F11)");

            JButton launcherFullScreenButton = new JButton("Full Screen");
            launcherFullScreenButton.setToolTipText("Toggle Full Screen (F11)");

            FullScreenController fullScreen = new FullScreenController(
                frame, gameFullScreenButton, analysisFullScreenButton, launcherFullScreenButton
            );
            gameFullScreenButton.addActionListener(e -> fullScreen.toggleFullScreen());
            analysisFullScreenButton.addActionListener(e -> fullScreen.toggleFullScreen());

            // Sync button labels on return in case the user exited full screen via Escape or OS shortcuts.
            Runnable returnToLauncher = () -> {
                fullScreen.syncButtonLabels();
                cardLayout.show(rootPanel, CARD_LAUNCHER);
            };

            gamePanel.setReturnToLauncher(returnToLauncher);
            analysisPanel.setReturnToLauncher(returnToLauncher);

            JPanel gameScreen = createGameModeScreen(
                gamePanel,
                gameStatusLabel,
                gameFullScreenButton,
                returnToLauncher
            );

            JPanel analysisScreen = createAnalysisModeScreen(
                analysisPanel,
                analysisStatusLabel,
                analysisFullScreenButton,
                returnToLauncher
            );

            JPanel launcherScreen = createLauncherScreen(
                frame,
                cardLayout,
                rootPanel,
                gamePanel,
                analysisPanel,
                fullScreen,
                launcherFullScreenButton
            );

            rootPanel.add(launcherScreen, CARD_LAUNCHER);
            rootPanel.add(gameScreen, CARD_GAME);
            rootPanel.add(analysisScreen, CARD_ANALYSIS);
            cardLayout.show(rootPanel, CARD_LAUNCHER);

            installShortcuts(frame, fullScreen);

            // Set a sensible windowed size and centered location first so restoring from
            // maximized or full-screen mode later always has a valid fallback geometry.
            frame.setContentPane(rootPanel);
            frame.setSize(DEFAULT_WINDOW_SIZE);
            frame.setLocationRelativeTo(null);
            frame.setExtendedState(Frame.MAXIMIZED_BOTH);
            frame.setVisible(true);
        });
    }

    /**
     * Builds the launcher menu screen used to enter Game Mode, Analysis Mode, or toggle full screen.
     */
    @SuppressWarnings("unused")
	private static JPanel createLauncherScreen(
            JFrame frame,
            CardLayout cardLayout,
            JPanel rootPanel,
            ChessPanel gamePanel,
            ChessPanel analysisPanel,
            FullScreenController fullScreen,
            JButton toggleScreenButton) {

        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBackground(new Color(36, 38, 42));

        JPanel card = new JPanel();
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBackground(new Color(48, 52, 58));
        card.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(new Color(80, 86, 95), 1),
            BorderFactory.createEmptyBorder(36, 48, 36, 48)
        ));

        JLabel titleLabel = new JLabel("FIDE Chess");
        titleLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
        titleLabel.setFont(new Font("SansSerif", Font.BOLD, 32));
        titleLabel.setForeground(Color.WHITE);

        JLabel subtitleLabel = new JLabel("Independent Game Mode & Analysis Mode");
        subtitleLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
        subtitleLabel.setFont(new Font("SansSerif", Font.PLAIN, 14));
        subtitleLabel.setForeground(new Color(205, 210, 218));

        // Refresh status on entry so any state changes made before leaving remain accurately displayed.
        JButton gameModeButton = new JButton("Game Mode");
        gameModeButton.setAlignmentX(Component.CENTER_ALIGNMENT);
        gameModeButton.setFont(new Font("SansSerif", Font.BOLD, 16));
        gameModeButton.setMaximumSize(new Dimension(240, 44));
        gameModeButton.addActionListener(e -> {
            gamePanel.refreshStatus();
            cardLayout.show(rootPanel, CARD_GAME);
        });

        JButton analysisModeButton = new JButton("Analysis Mode");
        analysisModeButton.setAlignmentX(Component.CENTER_ALIGNMENT);
        analysisModeButton.setFont(new Font("SansSerif", Font.BOLD, 15));
        analysisModeButton.setMaximumSize(new Dimension(240, 42));
        analysisModeButton.addActionListener(e -> {
            analysisPanel.refreshStatus();
            cardLayout.show(rootPanel, CARD_ANALYSIS);
        });

        toggleScreenButton.setAlignmentX(Component.CENTER_ALIGNMENT);
        toggleScreenButton.setFont(new Font("SansSerif", Font.PLAIN, 13));
        toggleScreenButton.setMaximumSize(new Dimension(240, 34));
        toggleScreenButton.addActionListener(e -> fullScreen.toggleFullScreen());

        // Release exclusive full screen explicitly before disposing so the display device
        // is never left stuck in an exclusive full-screen state after process exit.
        JButton exitLauncherButton = new JButton("Exit");
        exitLauncherButton.setAlignmentX(Component.CENTER_ALIGNMENT);
        exitLauncherButton.setFont(new Font("SansSerif", Font.PLAIN, 13));
        exitLauncherButton.setMaximumSize(new Dimension(240, 34));
        exitLauncherButton.addActionListener(e -> {
            fullScreen.exitExclusiveIfNeeded();
            frame.dispose();
            System.exit(0);
        });

        card.add(titleLabel);
        card.add(Box.createVerticalStrut(8));
        card.add(subtitleLabel);
        card.add(Box.createVerticalStrut(24));
        card.add(gameModeButton);
        card.add(Box.createVerticalStrut(12));
        card.add(analysisModeButton);
        card.add(Box.createVerticalStrut(14));
        card.add(toggleScreenButton);
        card.add(Box.createVerticalStrut(10));
        card.add(exitLauncherButton);

        panel.add(card);
        return panel;
    }

    /**
     * Builds the Game Mode screen containing the board, status header, and gameplay controls.
     */
    @SuppressWarnings( "unused")
	private static JPanel createGameModeScreen(
            ChessPanel gamePanel,
            JLabel statusLabel,
            JButton fullScreenButton,
            Runnable returnToLauncher) {

        JPanel gameScreen = new JPanel(new BorderLayout());

        JButton flipButton = new JButton("Flip");
        flipButton.setToolTipText("Flip board orientation");
        flipButton.addActionListener(e -> gamePanel.flipBoard());

        JButton proposeDrawButton = new JButton("Propose Draw");
        proposeDrawButton.addActionListener(e -> gamePanel.proposeDraw());

        JButton resignButton = new JButton("Resign");
        resignButton.setToolTipText("Resign the current game");
        resignButton.addActionListener(e -> gamePanel.resignGame());

        JButton newGameButton = new JButton("New Game");
        newGameButton.addActionListener(e -> gamePanel.resetGame());

        JButton exportPgnButton = new JButton("Export PGN");
        exportPgnButton.addActionListener(e -> gamePanel.exportPgnFile());

        JButton exitButton = new JButton("Exit");
        exitButton.setToolTipText("Return to main menu and keep current game");
        exitButton.addActionListener(e -> returnToLauncher.run());

        JPanel bottomBar = new JPanel(new FlowLayout(FlowLayout.CENTER));
        bottomBar.add(flipButton);
        bottomBar.add(proposeDrawButton);
        bottomBar.add(resignButton);
        bottomBar.add(newGameButton);
        bottomBar.add(exportPgnButton);
        bottomBar.add(fullScreenButton);
        bottomBar.add(exitButton);

        gameScreen.add(statusLabel, BorderLayout.NORTH);
        gameScreen.add(gamePanel, BorderLayout.CENTER);
        gameScreen.add(bottomBar, BorderLayout.SOUTH);
        return gameScreen;
    }

    /**
     * Builds the Analysis Mode screen containing the replayable board and navigation bar.
     */
    @SuppressWarnings("unused")
	private static JPanel createAnalysisModeScreen(
            ChessPanel analysisPanel,
            JLabel statusLabel,
            JButton fullScreenButton,
            Runnable returnToLauncher) {

        JPanel analysisScreen = new JPanel(new BorderLayout());

        JButton exitButton = new JButton("Exit");
        exitButton.setToolTipText("Return to main menu and keep current analysis");
        exitButton.addActionListener(e -> returnToLauncher.run());

        JPanel bottomBar = new JPanel(new FlowLayout(FlowLayout.CENTER));
        bottomBar.add(fullScreenButton);
        bottomBar.add(exitButton);

        analysisScreen.add(statusLabel, BorderLayout.NORTH);
        analysisScreen.add(analysisPanel, BorderLayout.CENTER);
        analysisScreen.add(bottomBar, BorderLayout.SOUTH);
        return analysisScreen;
    }

    /**
     * Registers F11 to toggle full screen and Escape to exit full screen across the window.
     */
    private static void installShortcuts(JFrame frame, FullScreenController fullScreen) {
        JRootPane root = frame.getRootPane();
        // WHEN_IN_FOCUSED_WINDOW ensures shortcuts work regardless of which child control holds focus.
        InputMap inputMap = root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
        ActionMap actionMap = root.getActionMap();

        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_F11, 0), "toggleFullScreen");
        actionMap.put("toggleFullScreen", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                fullScreen.toggleFullScreen();
            }
        });

        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "exitFullScreen");
        actionMap.put("exitFullScreen", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (fullScreen.isFullScreen()) {
                    fullScreen.setFullScreen(false);
                }
            }
        });
    }

    /**
     * Manages full-screen transitions and restores prior window bounds and state on exit.
     */
    private static final class FullScreenController {

        private final JFrame frame;
        private final JButton[] toggleButtons;
        private boolean fullScreen = false;
        private boolean transitioning = false;
        private GraphicsDevice exclusiveDevice;
        private Rectangle previousBounds;
        private int previousExtendedState;
        private Dimension previousMinSize;

        /**
         * Creates a full-screen controller for the given frame and keeps toggle buttons labeled in sync.
         */
        FullScreenController(JFrame frame, JButton... toggleButtons) {
            this.frame = frame;
            this.toggleButtons = toggleButtons;
            syncButtonLabels();
        }

        /**
         * Returns whether the application window is currently in full-screen mode.
         */
        boolean isFullScreen() {
            return fullScreen;
        }

        /**
         * Updates all registered full-screen toggle buttons to reflect the current window state.
         */
        void syncButtonLabels() {
            String text = fullScreen ? "Exit Full Screen" : "Full Screen";
            for (JButton button : toggleButtons) {
                if (button != null) button.setText(text);
            }
        }

        /**
         * Toggles full-screen mode between enabled and disabled.
         */
        void toggleFullScreen() {
            setFullScreen(!fullScreen);
        }

        /**
         * Releases exclusive full-screen mode on the graphics device before disposing the window.
         */
        void exitExclusiveIfNeeded() {
            if (exclusiveDevice != null && exclusiveDevice.getFullScreenWindow() == frame) {
                exclusiveDevice.setFullScreenWindow(null);
                exclusiveDevice = null;
            }
        }

        /**
         * Computes a safe centered fallback window rectangle if no previous windowed bounds were saved.
         */
        private Rectangle computeFallbackWindowBounds(GraphicsConfiguration gc) {
            Rectangle screen = (gc != null)
                ? gc.getBounds()
                : new Rectangle(Toolkit.getDefaultToolkit().getScreenSize());
            // Leave an 80-pixel margin while respecting MIN_WINDOW_SIZE so restore never collapses the UI.
            int w = Math.min(DEFAULT_WINDOW_SIZE.width, Math.max(MIN_WINDOW_SIZE.width, screen.width - 80));
            int h = Math.min(DEFAULT_WINDOW_SIZE.height, Math.max(MIN_WINDOW_SIZE.height, screen.height - 80));
            int x = screen.x + (screen.width - w) / 2;
            int y = screen.y + (screen.height - h) / 2;
            return new Rectangle(x, y, w, h);
        }

        /**
         * Enables or disables full-screen mode using exclusive full screen when supported or an undecorated window fallback.
         */
        void setFullScreen(boolean enable) {
            if (enable == fullScreen || transitioning) return;
            // Guard against re-entrant state transitions triggered by window focus or decoration changes.
            transitioning = true;

            try {
                GraphicsConfiguration gc = frame.getGraphicsConfiguration();
                GraphicsDevice device = (gc != null)
                    ? gc.getDevice()
                    : GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice();

                if (enable) {
                    int currentState = frame.getExtendedState();
                    previousExtendedState = currentState;
                    previousMinSize = frame.getMinimumSize();
                    // Only overwrite previousBounds when not maximized, because maximized bounds cover the whole screen.
                    if ((currentState & Frame.MAXIMIZED_BOTH) == 0) {
                        previousBounds = frame.getBounds();
                    } else if (previousBounds == null) {
                        previousBounds = computeFallbackWindowBounds(gc);
                    }

                    fullScreen = true;
                    syncButtonLabels();

                    // Temporarily zero out the minimum size so full-screen bounds are never constrained by it.
                    if (device != null && device.isFullScreenSupported()) {
                        frame.setMinimumSize(new Dimension(0, 0));
                        exclusiveDevice = device;
                        device.setFullScreenWindow(frame);
                    } else {
                        // Fall back to an undecorated borderless window when exclusive full screen is unavailable.
                        // Swing forbids calling setUndecorated on a displayable frame, so dispose and re-show it.
                        Rectangle screenBounds = (gc != null)
                            ? gc.getBounds()
                            : new Rectangle(Toolkit.getDefaultToolkit().getScreenSize());
                        frame.dispose();
                        frame.setUndecorated(true);
                        frame.setExtendedState(Frame.NORMAL);
                        frame.setMinimumSize(new Dimension(0, 0));
                        frame.setBounds(screenBounds);
                        frame.setVisible(true);
                    }

                    frame.toFront();
                    frame.requestFocusInWindow();
                } else {
                    fullScreen = false;
                    syncButtonLabels();

                    if (exclusiveDevice != null) {
                        exclusiveDevice.setFullScreenWindow(null);
                        exclusiveDevice = null;
                    } else if (frame.isUndecorated()) {
                        // Dispose before restoring decorations so Swing allows changing undecorated status.
                        frame.dispose();
                        frame.setUndecorated(false);
                    }

                    frame.setMinimumSize(previousMinSize != null ? previousMinSize : MIN_WINDOW_SIZE);

                    Rectangle restoreBounds = (previousBounds != null)
                        ? previousBounds
                        : computeFallbackWindowBounds(gc);

                    // Set bounds before MAXIMIZED_BOTH so unmaximizing later still has valid normal bounds.
                    if ((previousExtendedState & Frame.MAXIMIZED_BOTH) == Frame.MAXIMIZED_BOTH) {
                        frame.setBounds(restoreBounds);
                        frame.setExtendedState(Frame.MAXIMIZED_BOTH);
                    } else {
                        frame.setBounds(restoreBounds);
                        frame.setExtendedState(Frame.NORMAL);
                    }

                    if (!frame.isDisplayable()) frame.setVisible(true);
                    frame.toFront();
                    frame.requestFocusInWindow();
                }

                frame.revalidate();
                frame.repaint();
            } finally {
                transitioning = false;
            }
        }
    }
}