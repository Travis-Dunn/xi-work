package com.imet.error;

import com.imet.theme.Colors;

import javax.swing.*;
import java.awt.*;

public class ErrorHandler {

    /**
     * Why something failed, in a few words for the screen: the message of
     * the exception or of what caused it, never a class name with a
     * package.
     */
    public static String reason(Throwable e) {
        Throwable cause = (e instanceof java.util.concurrent.ExecutionException
                && e.getCause() != null) ? e.getCause() : e;
        return (cause.getMessage() != null && !cause.getMessage().isBlank())
                ? cause.getMessage() : cause.getClass().getSimpleName();
    }

    private static final String MISSING_STR = "MISSING STR";

    /**
     * Draws a side effect free error dialog in the center of the screen,
     * with its heading in the SoW's red.
     *
     * @param title Title
     * @param hdg   Heading
     * @param msg   Message
     */
    public static void ShowDialog(String title, String hdg, String msg) {
        title = title != null ? title : MISSING_STR;
        hdg = hdg != null ? hdg : MISSING_STR;
        msg = msg != null ? msg : MISSING_STR;

        JDialog dlg = new JDialog((Window) null, title);

        dlg.setModal(false);
        dlg.setResizable(false);

        JPanel pnl = new JPanel();
        pnl.setLayout(new BoxLayout(pnl, BoxLayout.Y_AXIS));
        pnl.setBorder(BorderFactory.createEmptyBorder(
                16, 20, 16, 20));
        pnl.setBackground(Colors.GREY);

        JLabel header = new JLabel(hdg);
        header.setFont(header.getFont().deriveFont(Font.BOLD, 15f));
        // Errors are red; orange is for warnings (SoW #6, #7).
        header.setForeground(Colors.RED);
        header.setAlignmentX(Component.LEFT_ALIGNMENT);
        pnl.add(header);

        pnl.add(Box.createVerticalStrut(10));


        JLabel body = new JLabel("<html><body style='width:300px;'>"
                + msg + "</body></html>");
        body.setFont(body.getFont().deriveFont(Font.PLAIN, 13f));
        body.setAlignmentX(Component.LEFT_ALIGNMENT);
        pnl.add(body);

        pnl.add(Box.createVerticalStrut(14));

        JButton dismissButton = new JButton("OK");
        dismissButton.setAlignmentX(Component.LEFT_ALIGNMENT);
        dismissButton.addActionListener(e -> dlg.dispose());
        pnl.add(dismissButton);

        dlg.setContentPane(pnl);
        dlg.pack();
        dlg.setLocationRelativeTo(null);
        dlg.setAlwaysOnTop(true);
        dlg.setVisible(true);
    }
}
