package com.imet.ui;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;

/**
 * The three-dot button that opens the application menu (SoW #2). One sits
 * at the top right of every tab's content.
 */
public class MenuButton extends JButton {

    public MenuButton() {
        setPreferredSize(new Dimension(36, 28));
        setContentAreaFilled(false);
        setBorderPainted(false);
        setFocusPainted(false);
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        setToolTipText("Menu");
        addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (SwingUtilities.getWindowAncestor(MenuButton.this) instanceof MainFrame frame) {
                    frame.showAppMenu(MenuButton.this);
                }
            }
        });
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        int dotSize = 4;
        int cx = getWidth() / 2;
        int cy = getHeight() / 2;
        g2.setColor(new Color(0x555555));
        for (int dy = -8; dy <= 8; dy += 8) {
            g2.fill(new Ellipse2D.Double(cx - dotSize / 2.0, cy + dy - dotSize / 2.0,
                    dotSize, dotSize));
        }
        g2.dispose();
    }
}
