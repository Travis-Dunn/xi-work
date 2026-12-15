package com.imet.ui;

import com.imet.error.ErrorHandler;

import javax.swing.*;
import javax.swing.text.DefaultFormatter;
import javax.swing.text.DefaultFormatterFactory;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.math.BigDecimal;
import java.text.ParseException;

/**
 * Makes a number spinner say what it refuses. A spinner by default puts
 * its last value back when what was typed is out of range or not a
 * number, without a word, and takes "5abc" as 5. One set up here takes
 * only a plain decimal number within its range; anything else stays in
 * the field, a dialog states the rule, and {@link JSpinner#commitEdit}
 * fails until it is corrected. The decimal point is a full stop on every
 * system.
 */
public final class NumberInput {

    private NumberInput() { }

    /**
     * @param spinner  one with a {@link SpinnerNumberModel} that has a
     *                 minimum and a maximum
     * @param decimals the most decimal places taken and shown; 0 for whole
     *                 numbers
     * @param rule     what the field takes, as a sentence for the dialog
     */
    public static void restrict(JSpinner spinner, int decimals, String rule) {
        SpinnerNumberModel model = (SpinnerNumberModel) spinner.getModel();
        BigDecimal min = new BigDecimal(model.getMinimum().toString());
        BigDecimal max = new BigDecimal(model.getMaximum().toString());
        boolean whole = model.getValue() instanceof Integer;

        DefaultFormatter formatter = new DefaultFormatter() {
            @Override
            public Object stringToValue(String text) throws ParseException {
                String typed = (text == null) ? "" : text.trim();
                if (!typed.matches("[+-]?(\\d+\\.?\\d*|\\.\\d+)")) {
                    throw new ParseException(typed, 0);
                }
                BigDecimal number = new BigDecimal(typed);
                if (number.stripTrailingZeros().scale() > decimals
                        || number.compareTo(min) < 0 || number.compareTo(max) > 0) {
                    throw new ParseException(typed, 0);
                }
                return whole ? (Object) number.intValueExact() : (Object) number.doubleValue();
            }

            @Override
            public String valueToString(Object value) {
                if (!(value instanceof Number number)) {
                    return "";
                }
                BigDecimal shown = new BigDecimal(number.toString())
                        .setScale(decimals, java.math.RoundingMode.HALF_UP).stripTrailingZeros();
                return (shown.signum() == 0) ? "0" : shown.toPlainString();
            }
        };
        formatter.setOverwriteMode(false);

        JFormattedTextField field = ((JSpinner.DefaultEditor) spinner.getEditor()).getTextField();
        field.setFormatterFactory(new DefaultFormatterFactory(formatter));
        field.setFocusLostBehavior(JFormattedTextField.COMMIT);
        field.addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                if (!e.isTemporary() && !field.isEditValid()) {
                    // Later, so that a click that took the focus finishes first.
                    SwingUtilities.invokeLater(
                            () -> ErrorHandler.ShowDialog("Error", "Invalid Entry", rule));
                }
            }
        });
    }
}
