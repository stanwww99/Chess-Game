package ChessGameApp;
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
        // Push UI setup onto the EDT so Swing components are built and updated safely.
        SwingUtilities.invokeLater(() -> {
            JFrame frame = new JFrame("FIDE Chess App");
            frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            frame.setMinimumSize(MIN_WINDOW_SIZE);

            // CardLayout swaps screens in place without destroying panels or wiping active games.
            CardLayout cardLayout = new CardLayout();
            JPanel rootPanel = new JPanel(cardLayout);

            // Separate labels keep each mode's status text from overwriting the other.
            JLabel gameStatusLabel = new JLabel("White to move | Score (W-B): 0 - 0", SwingConstants.CENTER);
            gameStatusLabel.setFont(new Font("SansSerif", Font.BOLD, 16));
            gameStatusLabel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

            JLabel analysisStatusLabel = new JLabel("White to move | Live Result: * | Score (W-B): 0 - 0", SwingConstants.CENTER);
            analysisStatusLabel.setFont(new Font("SansSerif", Font.BOLD, 16));
            analysisStatusLabel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

            // Use separate ChessPanel instances so live play and analysis stay independent.
            ChessPanel gamePanel = new ChessPanel(ChessPanel.Mode.GAME, gameStatusLabel);
            ChessPanel analysisPanel = new ChessPanel(ChessPanel.Mode.ANALYSIS, analysisStatusLabel);

            // Each screen gets its own button instance since one JButton can only sit in one parent.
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

            // Refresh button text when returning in case full screen was toggled outside the button.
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

            // Register all three cards upfront so switching between them is instant.
            rootPanel.add(launcherScreen, CARD_LAUNCHER);
            rootPanel.add(gameScreen, CARD_GAME);
            rootPanel.add(analysisScreen, CARD_ANALYSIS);
            cardLayout.show(rootPanel, CARD_LAUNCHER);

            installShortcuts(frame, fullScreen);

            // Give the frame a normal size and centered spot first so exiting full screen has a clean fallback.
            frame.setContentPane(rootPanel);
            frame.setSize(DEFAULT_WINDOW_SIZE);
            frame.setLocationRelativeTo(null);
            frame.setExtendedState(Frame.MAXIMIZED_BOTH);
            frame.setVisible(true);
        });
    }

    /**
     * Builds the launcher menu screen used to enter Game Mode, Analysis Mode, or toggle full screen.
     *
     * @param frame main application window
     * @param cardLayout layout managing screen transitions
     * @param rootPanel container holding all mode screens
     * @param gamePanel live gameplay panel
     * @param analysisPanel analysis mode panel
     * @param fullScreen controller handling full-screen transitions
     * @param toggleScreenButton button that toggles full-screen mode from the launcher
     * @return configured launcher screen panel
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

        // Center card container for the launcher title, buttons, and exit option.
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

        // Refresh status on entry so any changes made earlier stay up to date.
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

        // Clear exclusive full-screen mode before closing so the display isn't left locked.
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
     *
     * @param gamePanel panel rendering the live chess board and game state
     * @param statusLabel label showing turn, result, and score info
     * @param fullScreenButton button that toggles full-screen mode
     * @param returnToLauncher action that returns to the main menu
     * @return assembled Game Mode panel
     */
    @SuppressWarnings("unused")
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

        // Group gameplay action buttons cleanly along the bottom edge.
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
     *
     * @param analysisPanel panel for browsing moves and variations
     * @param statusLabel label showing current analysis status
     * @param fullScreenButton button that toggles full-screen mode
     * @param returnToLauncher action that returns to the main menu
     * @return assembled Analysis Mode panel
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
     *
     * @param frame application window receiving the key bindings
     * @param fullScreen controller managing full-screen state
     */
    private static void installShortcuts(JFrame frame, FullScreenController fullScreen) {
        JRootPane root = frame.getRootPane();
        // WHEN_IN_FOCUSED_WINDOW catches keys no matter which child component is focused.
        InputMap inputMap = root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
        ActionMap actionMap = root.getActionMap();

        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_F11, 0), "toggleFullScreen");
        actionMap.put("toggleFullScreen", new AbstractAction() {
            /**
             * Toggles full-screen mode when F11 is pressed.
             *
             * @param e triggered action event
             */
            @Override
            public void actionPerformed(ActionEvent e) {
                fullScreen.toggleFullScreen();
            }
        });

        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "exitFullScreen");
        actionMap.put("exitFullScreen", new AbstractAction() {
            /**
             * Exits full-screen mode when Escape is pressed while in full screen.
             *
             * @param e triggered action event
             */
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

        /** Target application window being toggled between windowed and full-screen states. */
        private final JFrame frame;

        /** Full-screen toggle buttons kept in sync across different screens. */
        private final JButton[] toggleButtons;

        /** Tracks whether full-screen mode is currently active. */
        private boolean fullScreen = false;

        /** Guards against overlapping full-screen transitions. */
        private boolean transitioning = false;

        /** Graphics device currently holding an exclusive full-screen window, if any. */
        private GraphicsDevice exclusiveDevice;

        /** Saved windowed bounds used when restoring from full screen. */
        private Rectangle previousBounds;

        /** Saved window extended state (such as normal or maximized) before entering full screen. */
        private int previousExtendedState;

        /** Saved minimum window size so it can be restored after full screen. */
        private Dimension previousMinSize;

        /**
         * Creates a full-screen controller for the given frame and keeps toggle buttons labeled in sync.
         *
         * @param frame target window to control
         * @param toggleButtons buttons whose labels should match the current full-screen state
         */
        FullScreenController(JFrame frame, JButton... toggleButtons) {
            this.frame = frame;
            this.toggleButtons = toggleButtons;
            syncButtonLabels();
        }

        /**
         * Returns whether the application window is currently in full-screen mode.
         *
         * @return {@code true} if full-screen mode is active, {@code false} otherwise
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
         *
         * @param gc graphics configuration of the target display, or {@code null} to use default screen size
         * @return centered fallback window bounds within screen limits
         */
        private Rectangle computeFallbackWindowBounds(GraphicsConfiguration gc) {
            Rectangle screen = (gc != null)
                ? gc.getBounds()
                : new Rectangle(Toolkit.getDefaultToolkit().getScreenSize());
            // Keep a small margin around the edges while honoring minimum window dimensions.
            int w = Math.min(DEFAULT_WINDOW_SIZE.width, Math.max(MIN_WINDOW_SIZE.width, screen.width - 80));
            int h = Math.min(DEFAULT_WINDOW_SIZE.height, Math.max(MIN_WINDOW_SIZE.height, screen.height - 80));
            int x = screen.x + (screen.width - w) / 2;
            int y = screen.y + (screen.height - h) / 2;
            return new Rectangle(x, y, w, h);
        }

        /**
         * Enables or disables full-screen mode using exclusive full screen when supported or an undecorated window fallback.
         *
         * @param enable {@code true} to enter full-screen mode, {@code false} to exit
         */
        void setFullScreen(boolean enable) {
            if (enable == fullScreen || transitioning) return;
            // Block re-entrant calls while window decorations or display modes are changing.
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
                    // Skip saving maximized bounds since they already fill the whole screen.
                    if ((currentState & Frame.MAXIMIZED_BOTH) == 0) {
                        previousBounds = frame.getBounds();
                    } else if (previousBounds == null) {
                        previousBounds = computeFallbackWindowBounds(gc);
                    }

                    fullScreen = true;
                    syncButtonLabels();

                    // Clear minimum size temporarily so full-screen sizing isn't held back.
                    if (device != null && device.isFullScreenSupported()) {
                        frame.setMinimumSize(new Dimension(0, 0));
                        exclusiveDevice = device;
                        device.setFullScreenWindow(frame);
                    } else {
                        // Swing requires disposing a frame before changing its undecorated flag.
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
                        // Dispose first so title bar decorations can be restored safely.
                        frame.dispose();
                        frame.setUndecorated(false);
                    }

                    frame.setMinimumSize(previousMinSize != null ? previousMinSize : MIN_WINDOW_SIZE);

                    Rectangle restoreBounds = (previousBounds != null)
                        ? previousBounds
                        : computeFallbackWindowBounds(gc);

                    // Apply bounds before MAXIMIZED_BOTH so unmaximizing later keeps normal bounds.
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