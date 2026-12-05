package es.carlos.visorpdf;

import android.content.Context;
import android.graphics.Color;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.widget.EditText;

/** Un párrafo de Word en pantalla: se lee normalmente y se puede editar al activar "Editar". */
final class ParaView extends EditText {

    private static final int EDIT_TYPE = InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES;

    final DocxDoc.Para para;
    private boolean editing;

    ParaView(Context c, DocxDoc.Para p) {
        super(c);
        para = p;
        setInputType(EDIT_TYPE);
        setBackground(null);
        setPadding(0, 2, 0, 2);
        setIncludeFontPadding(false);
        setTextColor(Color.BLACK);
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, p.basePt * DocxDoc.DISP);
        setLineSpacing(0f, 1.12f);
        setText(p.text, BufferType.EDITABLE);
        setEditing(false);
        addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c2) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c2) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (editing) para.dirty = true;
            }
        });
    }

    void setEditing(boolean on) {
        editing = on;
        if (on) {
            setInputType(EDIT_TYPE);
            setFocusable(true);
            setFocusableInTouchMode(true);
            setCursorVisible(true);
            setBackgroundColor(Color.argb(40, 255, 214, 0));
        } else {
            setKeyListener(null);
            setCursorVisible(false);
            setFocusable(false);
            setFocusableInTouchMode(false);
            setBackground(null);
        }
    }
}
