package io.nekohasekai.sagernet.ui;

import android.content.Context;
import android.os.Bundle;
import android.os.Looper;
import android.util.AttributeSet;

import io.github.rosemoe.sora.util.LongArrayList;
import io.github.rosemoe.sora.widget.CodeEditor;

public final class ConfigCodeEditor extends CodeEditor {
    private boolean rebuildingLayout;
    private Runnable layoutStateListener;
    private SearchHighlights searchHighlights;

    public interface SearchHighlights {
        void addForLine(int start, int end, LongArrayList positions);
    }

    public ConfigCodeEditor(Context context, AttributeSet attrs) {
        super(context, attrs);
        // MG.4: a steady caret and centered drops; Sora handles drag and its magnifier.
        setSelectionHandleStyle(new ConfigEditorHandleStyle(getDpUnit()));
        setCursorWidth(1.5f * getDpUnit());
        setCursorAnimationEnabled(false);
        setCursorBlinkPeriod(0);
    }

    public void setSearchHighlights(SearchHighlights highlights) {
        if (searchHighlights == highlights) return;
        searchHighlights = highlights;
        invalidate();
    }

    @Override
    protected void computeMatchedPositions(int line, LongArrayList positions) {
        positions.clear();
        if (searchHighlights == null) return;
        int start = getText().getCharIndex(line, 0);
        searchHighlights.addForLine(start, start + getText().getColumnCount(line), positions);
    }

    @Override
    public void setText(CharSequence text, boolean reuseContentObject, Bundle extraArguments) {
        // Sora notifies listeners and restarts the IME before calling createLayout().
        setLayoutBusy(true);
        super.setText(text, reuseContentObject, extraArguments);
    }

    @Override
    protected void createLayout(boolean clearWordwrapCache) {
        // Sora 0.23.4 marks the editor busy only after the layout worker starts.
        // Mark it before the current cache is cleared instead (upstream a5c6f41564).
        if (getText() != null) setLayoutBusy(true);
        super.createLayout(clearWordwrapCache);
    }

    @Override
    public void setLayoutBusy(boolean busy) {
        // Old workers can still try to write the flag after they have been superseded.
        if (Looper.myLooper() != Looper.getMainLooper()) return;
        super.setLayoutBusy(busy);
        if (rebuildingLayout == busy) return;
        rebuildingLayout = busy;
        if (layoutStateListener != null) layoutStateListener.run();
    }

    public boolean isRebuildingLayout() {
        return rebuildingLayout;
    }

    public void setLayoutStateListener(Runnable listener) {
        layoutStateListener = listener;
    }

    @Override
    public void cutText() {
        // A text-action popup can still hold a Cut action during a rebuild.
        if (isEditable()) super.cutText();
    }

    // A previously opened IME connection can call these through its context menu.
    @Override
    public void deleteText() {
        if (isEditable()) super.deleteText();
    }

    @Override
    public void undo() {
        if (isEditable()) super.undo();
    }

    @Override
    public void redo() {
        if (isEditable()) super.redo();
    }
}
