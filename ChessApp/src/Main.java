import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Entry-point class that provides a launcher screen (Start Game, PGN upload/clear, Exit)
 * and transitions into the chess board screen with replay, PGN export, and full-screen support.
 *
 * @author Stanley Weng
 * Date: Dec 21 2026
 */
public class Main {

    private static final String CARD_LAUNCHER = "launcher";
    private static final String CARD_GAME = "game";
    private static final String DEFAULT_PGN_LABEL = "No PGN uploaded (starts from initial position)";
    private static final Dimension DEFAULT_WINDOW_SIZE = new Dimension(1100, 760);
    private static final Dimension MIN_WINDOW_SIZE = new Dimension(640, 480);

    @SuppressWarnings("unused")
    public static void main(String[] args) {
        // Swing components are not thread-safe, so build and show the UI on the Event Dispatch Thread.
        SwingUtilities.invokeLater(() -> {
            JFrame frame = new JFrame("FIDE Chess App");
            frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            frame.setMinimumSize(MIN_WINDOW_SIZE);

            // CardLayout swaps between the launcher and game panels inside one window.
            CardLayout cardLayout = new CardLayout();
            JPanel rootPanel = new JPanel(cardLayout);

            // Shared status label passed into ChessPanel so turn, check, and FIDE score stay visible at the top.
            JLabel statusLabel = new JLabel("White to move | Score (W-B): 0 - 0", SwingConstants.CENTER);
            statusLabel.setFont(new Font("SansSerif", Font.BOLD, 16));
            statusLabel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

            ChessPanel boardPanel = new ChessPanel(statusLabel);

            JButton fullScreenButton = new JButton("Full Screen");
            fullScreenButton.setToolTipText("Toggle Full Screen (F11)");

            JButton launcherFullScreenButton = new JButton("Full Screen");
            launcherFullScreenButton.setToolTipText("Toggle Full Screen (F11)");

            // One controller manages both buttons so their labels stay synced across screens.
            FullScreenController fullScreen = new FullScreenController(
                frame,
                fullScreenButton,
                launcherFullScreenButton
            );
            fullScreenButton.addActionListener(e -> fullScreen.toggleFullScreen());

            // Atomic wrappers allow lambdas below to update PGN state without needing mutable fields.
            AtomicBoolean pgnLoaded = new AtomicBoolean(false);
            AtomicReference<String> loadedPgnFileName = new AtomicReference<>("");

            // Shows the user whether a PGN is loaded and how many half-moves are in it.
            JLabel uploadedFileLabel = new JLabel(DEFAULT_PGN_LABEL);
            uploadedFileLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
            uploadedFileLabel.setFont(new Font("SansSerif", Font.ITALIC, 12));
            uploadedFileLabel.setForeground(new Color(175, 205, 235));

            JButton clearPgnButton = new JButton("Clear PGN");
            clearPgnButton.setAlignmentX(Component.CENTER_ALIGNMENT);
            clearPgnButton.setFont(new Font("SansSerif", Font.PLAIN, 13));
            clearPgnButton.setMaximumSize(new Dimension(240, 34));
            clearPgnButton.setEnabled(false);

            // Refresh the launcher text whenever a PGN is loaded, cleared, or exited back to the menu.
            Runnable refreshLoadedPgnLabel = () -> {
                if (pgnLoaded.get()) {
                    String name = loadedPgnFileName.get();
                    String prefix = (name == null || name.isBlank()) ? "Loaded PGN" : "Loaded " + name;
                    uploadedFileLabel.setText(prefix + " (" + boardPanel.getLiveTotalMoves() + " half-moves)");
                    clearPgnButton.setEnabled(true);
                } else {
                    uploadedFileLabel.setText(DEFAULT_PGN_LABEL);
                    clearPgnButton.setEnabled(false);
                }
            };

            Runnable clearLoadedPgnState = () -> {
                pgnLoaded.set(false);
                loadedPgnFileName.set("");
                refreshLoadedPgnLabel.run();
            };

            clearPgnButton.addActionListener(e -> {
                clearLoadedPgnState.run();
                boardPanel.resetGame();
            });

            // Sync launcher PGN state if the user starts a new game from inside ChessPanel.
            boardPanel.setOnNewGame(() -> {
                clearLoadedPgnState.run();
                boardPanel.resetGame();
            });

            // Preserve loaded PGN state with live move count when returning to the launcher.
            Runnable returnToLauncher = () -> {
                refreshLoadedPgnLabel.run();
                fullScreen.syncButtonLabels();
                cardLayout.show(rootPanel, CARD_LAUNCHER);
            };
            boardPanel.setReturnToLauncher(returnToLauncher);

            JPanel gameScreen = createGameScreen(
                boardPanel,
                statusLabel,
                fullScreenButton,
                returnToLauncher,
                clearLoadedPgnState
            );

            JPanel launcherScreen = createLauncherScreen(
                frame,
                cardLayout,
                rootPanel,
                boardPanel,
                fullScreen,
                pgnLoaded,
                loadedPgnFileName,
                uploadedFileLabel,
                clearPgnButton,
                refreshLoadedPgnLabel,
                launcherFullScreenButton
            );

            // Add both screens to the card deck, starting on the launcher.
            rootPanel.add(launcherScreen, CARD_LAUNCHER);
            rootPanel.add(gameScreen, CARD_GAME);
            cardLayout.show(rootPanel, CARD_LAUNCHER);

            installShortcuts(frame, fullScreen);

            // Start maximized so the board has plenty of breathing room, while keeping default size ready for restore.
            frame.setContentPane(rootPanel);
            frame.setSize(DEFAULT_WINDOW_SIZE);
            frame.setLocationRelativeTo(null);
            frame.setExtendedState(Frame.MAXIMIZED_BOTH);
            frame.setVisible(true);
        });
    }

    /**
     * Builds the launcher screen with buttons to start a game, upload/clear a PGN file,
     * toggle full screen, or exit.
     */
    @SuppressWarnings("unused")
    private static JPanel createLauncherScreen(
            JFrame frame,
            CardLayout cardLayout,
            JPanel rootPanel,
            ChessPanel boardPanel,
            FullScreenController fullScreen,
            AtomicBoolean pgnLoaded,
            AtomicReference<String> loadedPgnFileName,
            JLabel uploadedFileLabel,
            JButton clearPgnButton,
            Runnable refreshLoadedPgnLabel,
            JButton toggleScreenButton) {

        // GridBagLayout with no constraints centers the inner card both horizontally and vertically.
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBackground(new Color(36, 38, 42));

        // BoxLayout stacks the title, status label, and buttons neatly in a single column.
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

        JLabel subtitleLabel = new JLabel("Standard FIDE Scoring (1 - 0 / 0.5 - 0.5 / 0 - 1) & PGN Replay");
        subtitleLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
        subtitleLabel.setFont(new Font("SansSerif", Font.PLAIN, 14));
        subtitleLabel.setForeground(new Color(205, 210, 218));

        JButton startGameButton = new JButton("Start Game");
        startGameButton.setAlignmentX(Component.CENTER_ALIGNMENT);
        startGameButton.setFont(new Font("SansSerif", Font.BOLD, 16));
        startGameButton.setMaximumSize(new Dimension(240, 44));
        startGameButton.addActionListener(e -> {
            // Only reset to the opening position if no PGN is currently loaded.
            if (!pgnLoaded.get()) {
                boardPanel.resetGame();
            }
            cardLayout.show(rootPanel, CARD_GAME);
        });

        JButton uploadPgnButton = new JButton("Upload PGN File");
        uploadPgnButton.setAlignmentX(Component.CENTER_ALIGNMENT);
        uploadPgnButton.setFont(new Font("SansSerif", Font.PLAIN, 14));
        uploadPgnButton.setMaximumSize(new Dimension(240, 38));
        uploadPgnButton.addActionListener(e -> {
            JFileChooser chooser = new JFileChooser();
            chooser.setDialogTitle("Select a PGN Game File");
            chooser.setFileFilter(new FileNameExtensionFilter("Portable Game Notation (*.pgn)", "pgn"));
            if (chooser.showOpenDialog(frame) == JFileChooser.APPROVE_OPTION) {
                File selected = chooser.getSelectedFile();
                try {
                    String content = Files.readString(selected.toPath(), StandardCharsets.UTF_8);
                    ChessBoard.PgnLoadResult loadResult = boardPanel.loadPgnText(content);
                    pgnLoaded.set(true);
                    loadedPgnFileName.set(selected.getName());
                    refreshLoadedPgnLabel.run();
                    cardLayout.show(rootPanel, CARD_GAME);

                    // Let the user know if a malformed or unsupported SAN move stopped parsing early.
                    if (loadResult.stoppedEarly()) {
                        JOptionPane.showMessageDialog(
                            frame,
                            "Loaded " + loadResult.loadedPlies()
                                + " half-moves before stopping at an unrecognized token: \""
                                + loadResult.invalidToken() + "\".",
                            "Partial PGN Load",
                            JOptionPane.WARNING_MESSAGE
                        );
                    }
                } catch (IOException ex) {
                    JOptionPane.showMessageDialog(
                        frame,
                        "Could not read PGN file:\n" + ex.getMessage(),
                        "Upload Error",
                        JOptionPane.ERROR_MESSAGE
                    );
                }
            }
        });

        toggleScreenButton.setAlignmentX(Component.CENTER_ALIGNMENT);
        toggleScreenButton.setFont(new Font("SansSerif", Font.PLAIN, 13));
        toggleScreenButton.setMaximumSize(new Dimension(240, 34));
        toggleScreenButton.addActionListener(e -> fullScreen.toggleFullScreen());

        JButton exitLauncherButton = new JButton("Exit");
        exitLauncherButton.setAlignmentX(Component.CENTER_ALIGNMENT);
        exitLauncherButton.setFont(new Font("SansSerif", Font.PLAIN, 13));
        exitLauncherButton.setMaximumSize(new Dimension(240, 34));
        exitLauncherButton.addActionListener(e -> {
            // Release exclusive full screen cleanly before disposing the frame so the OS display isn't stuck.
            fullScreen.exitExclusiveIfNeeded();
            frame.dispose();
            System.exit(0);
        });

        // Vertical struts give even spacing between elements inside BoxLayout.
        card.add(titleLabel);
        card.add(Box.createVerticalStrut(8));
        card.add(subtitleLabel);
        card.add(Box.createVerticalStrut(18));
        card.add(uploadedFileLabel);
        card.add(Box.createVerticalStrut(22));
        card.add(startGameButton);
        card.add(Box.createVerticalStrut(12));
        card.add(uploadPgnButton);
        card.add(Box.createVerticalStrut(12));
        card.add(clearPgnButton);
        card.add(Box.createVerticalStrut(12));
        card.add(toggleScreenButton);
        card.add(Box.createVerticalStrut(12));
        card.add(exitLauncherButton);

        panel.add(card);
        return panel;
    }

    /**
     * Builds the active game screen, wiring New Game to clear any uploaded PGN indicator
     * and Exit to return to the launcher screen.
     */
    @SuppressWarnings("unused")
    private static JPanel createGameScreen(
            ChessPanel boardPanel,
            JLabel statusLabel,
            JButton fullScreenButton,
            Runnable returnToLauncher,
            Runnable clearLoadedPgnState) {

        JPanel gameScreen = new JPanel(new BorderLayout());

        // New Game clears any loaded PGN badge because the user is starting fresh from move 0.
        JButton newGameButton = new JButton("New Game");
        newGameButton.addActionListener(e -> {
            clearLoadedPgnState.run();
            boardPanel.resetGame();
        });

        JButton proposeDrawButton = new JButton("Propose Draw");
        proposeDrawButton.addActionListener(e -> boardPanel.proposeDraw());

        // Exit goes back to the launcher without wiping the game in progress.
        JButton exitButton = new JButton("Exit");
        exitButton.setToolTipText("Return to the launcher screen");
        exitButton.addActionListener(e -> returnToLauncher.run());

        JPanel bottomBar = new JPanel(new FlowLayout(FlowLayout.CENTER));
        bottomBar.add(proposeDrawButton);
        bottomBar.add(newGameButton);
        bottomBar.add(fullScreenButton);
        bottomBar.add(exitButton);

        gameScreen.add(statusLabel, BorderLayout.NORTH);
        gameScreen.add(boardPanel, BorderLayout.CENTER);
        gameScreen.add(bottomBar, BorderLayout.SOUTH);
        return gameScreen;
    }

    /**
     * Registers F11 to toggle full screen and Escape to exit full screen when active.
     * Uses WHEN_IN_FOCUSED_WINDOW so shortcuts work regardless of which child component has focus.
     */
    @SuppressWarnings("unused")
    private static void installShortcuts(JFrame frame, FullScreenController fullScreen) {
        JRootPane root = frame.getRootPane();
        InputMap inputMap = root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
        ActionMap actionMap = root.getActionMap();

        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_F11, 0), "toggleFullScreen");
        actionMap.put("toggleFullScreen", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                fullScreen.toggleFullScreen();
            }
        });

        // Escape only exits full screen so it doesn't interfere with normal UI behavior otherwise.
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
     * Manages toggling a JFrame between windowed/maximized mode and full-screen mode,
     * preferring GraphicsDevice exclusive full-screen when supported and keeping toggle labels synced.
     */
    private static final class FullScreenController {

        private final JFrame frame;
        private final JButton[] toggleButtons;
        private boolean fullScreen = false;
        private boolean transitioning = false; // Guards against re-entrant toggles mid-transition.
        private GraphicsDevice exclusiveDevice;
        private Rectangle previousBounds;
        private int previousExtendedState;
        private Dimension previousMinSize;

        FullScreenController(JFrame frame, JButton... toggleButtons) {
            this.frame = frame;
            this.toggleButtons = toggleButtons;
            syncButtonLabels();
        }

        boolean isFullScreen() {
            return fullScreen;
        }

        void syncButtonLabels() {
            String text = fullScreen ? "Exit Full Screen" : "Full Screen";
            for (JButton button : toggleButtons) {
                if (button != null) {
                    button.setText(text);
                }
            }
        }

        void toggleFullScreen() {
            setFullScreen(!fullScreen);
        }

        void exitExclusiveIfNeeded() {
            if (exclusiveDevice != null && exclusiveDevice.getFullScreenWindow() == frame) {
                exclusiveDevice.setFullScreenWindow(null);
                exclusiveDevice = null;
            }
        }

        // Calculates a centered windowed size when exiting full screen if the app started maximized.
        private Rectangle computeFallbackWindowBounds(GraphicsConfiguration gc) {
            Rectangle screen = (gc != null)
                ? gc.getBounds()
                : new Rectangle(Toolkit.getDefaultToolkit().getScreenSize());
            int w = Math.min(DEFAULT_WINDOW_SIZE.width, Math.max(MIN_WINDOW_SIZE.width, screen.width - 80));
            int h = Math.min(DEFAULT_WINDOW_SIZE.height, Math.max(MIN_WINDOW_SIZE.height, screen.height - 80));
            int x = screen.x + (screen.width - w) / 2;
            int y = screen.y + (screen.height - h) / 2;
            return new Rectangle(x, y, w, h);
        }

        void setFullScreen(boolean enable) {
            if (enable == fullScreen || transitioning) {
                return;
            }
            transitioning = true;

            try {
                // Use the display the frame is currently on so multi-monitor setups behave naturally.
                GraphicsConfiguration gc = frame.getGraphicsConfiguration();
                GraphicsDevice device = (gc != null)
                    ? gc.getDevice()
                    : GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice();

                if (enable) {
                    int currentState = frame.getExtendedState();
                    previousExtendedState = currentState;
                    previousMinSize = frame.getMinimumSize();
                    if ((currentState & Frame.MAXIMIZED_BOTH) == 0) {
                        previousBounds = frame.getBounds();
                    } else if (previousBounds == null) {
                        previousBounds = computeFallbackWindowBounds(gc);
                    }

                    fullScreen = true;
                    syncButtonLabels();

                    // Temporarily clear min size so window managers don't constrain full-screen sizing.
                    if (device != null && device.isFullScreenSupported()) {
                        frame.setMinimumSize(new Dimension(0, 0));
                        exclusiveDevice = device;
                        device.setFullScreenWindow(frame);
                    } else {
                        // Fallback: Swing requires dispose() before changing setUndecorated().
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
                        // Dispose first so we can restore normal title bar / window borders.
                        frame.dispose();
                        frame.setUndecorated(false);
                    }

                    frame.setMinimumSize(previousMinSize != null ? previousMinSize : MIN_WINDOW_SIZE);

                    Rectangle restoreBounds = (previousBounds != null)
                        ? previousBounds
                        : computeFallbackWindowBounds(gc);

                    // Restore both bounds and maximized state cleanly when leaving full screen.
                    if ((previousExtendedState & Frame.MAXIMIZED_BOTH) == Frame.MAXIMIZED_BOTH) {
                        frame.setBounds(restoreBounds);
                        frame.setExtendedState(Frame.MAXIMIZED_BOTH);
                    } else {
                        frame.setBounds(restoreBounds);
                        frame.setExtendedState(Frame.NORMAL);
                    }

                    // If we disposed the frame above to toggle decorations, make it visible again.
                    if (!frame.isDisplayable()) {
                        frame.setVisible(true);
                    }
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