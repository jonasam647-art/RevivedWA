package com.revivedwa.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.LinearLayout;
import com.revivedwa.wa.EmojiIndex;
import java.util.List;

/** The panel under the message box: category tabs and a grid of emoji. */
public final class EmojiPicker extends LinearLayout {
    public interface Listener { void onEmoji(String text); }

    /** A square that shows one emoji. */
    static final class Cell extends View {
        int cell = -1;
        int tab = -1;          // >= 0: show a category icon instead of an emoji
        boolean selected;
        Cell(Context c) { super(c); }
        protected void onDraw(Canvas canvas) {
            if (selected) canvas.drawColor(Color.argb(90, 80, 140, 220));
            if (cell < 0 && tab < 0) return;
            int w = getWidth(), h = getHeight();
            int s = Math.min(w, h) * 3 / 4;
            Rect r = new Rect((w - s) / 2, (h - s) / 2, (w - s) / 2 + s, (h - s) / 2 + s);
            if (tab >= 0) Emoji.drawTab(getContext(), canvas, tab, r); else Emoji.draw(canvas, cell, r);
        }
    }

    private final EmojiIndex index;
    private final Listener listener;
    private final Cell[] tabs = new Cell[EmojiIndex.CATEGORIES.length];
    private final GridView grid;
    private List<Integer> cells;

    public EmojiPicker(Context ctx, Listener l) {
        super(ctx);
        listener = l;
        index = Emoji.index(ctx);
        setOrientation(VERTICAL);
        setBackgroundColor(Color.rgb(30, 34, 38));
        float d = ctx.getResources().getDisplayMetrics().density;
        LinearLayout tabRow = new LinearLayout(ctx);
        tabRow.setOrientation(HORIZONTAL);
        for (int i = 0; i < tabs.length; i++) {
            final int cat = i;
            Cell t = new Cell(ctx);
            List<Integer> pc = index == null ? null : index.pickerCells(i);
            t.tab = i;
            t.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { select(cat); } });
            tabs[i] = t;
            tabRow.addView(t, new LayoutParams(0, (int) (40 * d), 1));
        }
        addView(tabRow);
        grid = new GridView(ctx);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth((int) (44 * d));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setGravity(Gravity.CENTER);
        grid.setAdapter(new BaseAdapter() {
            public int getCount() { return cells == null ? 0 : cells.size(); }
            public Object getItem(int i) { return null; }
            public long getItemId(int i) { return i; }
            public View getView(int i, View v, ViewGroup p) {
                Cell c = v instanceof Cell ? (Cell) v : new Cell(getContext());
                float dd = getResources().getDisplayMetrics().density;
                c.setLayoutParams(new AbsListViewLP((int) (44 * dd)));
                c.cell = cells.get(i).intValue();
                c.invalidate();
                return c;
            }
        });
        grid.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                if (index != null && cells != null) listener.onEmoji(index.textOf(cells.get(pos).intValue()));
            }
        });
        addView(grid, new LayoutParams(ViewGroup.LayoutParams.FILL_PARENT, 0, 1));
        select(0);
    }

    private static final class AbsListViewLP extends android.widget.AbsListView.LayoutParams {
        AbsListViewLP(int size) { super(size, size); }
    }

    /** Called when another emoji sheet has been loaded. */
    public void refreshViews() {
        for (int i = 0; i < grid.getChildCount(); i++) grid.getChildAt(i).invalidate();
    }

    private void select(int cat) {
        if (index == null) return;
        cells = index.pickerCells(cat);
        for (int i = 0; i < tabs.length; i++) { tabs[i].selected = i == cat; tabs[i].invalidate(); }
        ((BaseAdapter) grid.getAdapter()).notifyDataSetChanged();
        grid.setSelection(0);
    }
}
