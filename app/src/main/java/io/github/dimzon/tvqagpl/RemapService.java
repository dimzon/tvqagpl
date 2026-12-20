/* tvQaGPL — свободный ремаппер кнопок пульта для Android TV.
 * Copyright (C) 2026 Dmitry Alexandrov
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */
package io.github.dimzon.tvqagpl;

import android.accessibilityservice.AccessibilityService;
import android.graphics.PixelFormat;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Служба спецвозможностей: перехватывает кнопки пульта (flagRequestFilterKeyEvents)
 * и выполняет назначенные действия. Назначенное кнопкой событие поглощается
 * (return true), неназначенное проходит в систему как есть.
 */
public final class RemapService extends AccessibilityService {

    private static final String TAG = "tvQaGPL";

    private static volatile RemapService instance;

    /** Корневой view панели быстрых действий; null — панель закрыта. */
    private View panelView;

    /** Тайлы панели (последний — «закрыть»); фокус ведём сами по индексу. */
    private final List<Button> panelButtons = new ArrayList<>();
    private int panelFocus;

    @Override
    protected void onServiceConnected() {
        instance = this;
        Log.d("tvQaGPL", "connected");
    }

    @Override
    public void onDestroy() {
        hidePanel();
        instance = null;
        super.onDestroy();
    }

    /** Живет ли служба (для статусной строки в приложении). */
    public static boolean isRunning() {
        return instance != null;
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        int code = event.getKeyCode();

        // Панель открыта: навигацию и ОК ведём сами (не зависим от фокуса окна и kl бокса).
        if (panelView != null) {
            switch (code) {
                case KeyEvent.KEYCODE_BACK:
                    hidePanel();
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    movePanelFocus(1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    movePanelFocus(-1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    movePanelFocus(4);
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                    movePanelFocus(-4);
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_SPACE:
                    activatePanelTile();
                    return true;
                default:
                    break;
            }
        }

        Action action = Mappings.get(this, code);
        if (action == null) return false;
        action.apply(this);
        return true;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // События окон не нужны: работа только по кнопкам.
    }

    @Override
    public void onInterrupt() {
        // Прерываний фидбэка нет: фидбэк не используется.
    }

    /** Открывает панель, если закрыта; закрывает, если открыта. */
    public void togglePanel() {
        if (panelView == null) showPanel(); else hidePanel();
    }

    /**
     * Панель быстрых действий: полноэкранный TYPE_ACCESSIBILITY_OVERLAY
     * (спецвозможностям разрешён без SYSTEM_ALERT_WINDOW). Сетка тайлов —
     * launchable-приложения бокса. Навигацию и ОК ведём сами в onKeyEvent
     * (фокус-индекс + setSelected) — не зависим от фокуса окна и kl бокса.
     */
    private void showPanel() {
        if (panelView != null) return;
        int pad = dp(20);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xEE14101F);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("tvQaGPL — быстрые действия");
        title.setTextSize(24);
        root.addView(title);

        TextView hint = new TextView(this);
        hint.setText("D-pad — выбор, OK — запустить, BACK — закрыть");
        hint.setTextSize(13);
        root.addView(hint, margin());

        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(4);
        panelButtons.clear();
        panelFocus = 0;
        List<android.content.pm.ResolveInfo> apps = AppLauncher.launchable(this);
        int count = Math.min(apps.size(), 12);
        for (int i = 0; i < count; i++) {
            final android.content.pm.ResolveInfo ri = apps.get(i);
            Button tile = new Button(this);
            tile.setText(AppLauncher.label(this, ri));
            tile.setAllCaps(false);
            tile.setOnClickListener(v -> {
                hidePanel();
                startActivity(AppLauncher.launchIntent(ri));
            });
            GridLayout.LayoutParams glp = new GridLayout.LayoutParams();
            glp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
            glp.width = 0;
            int m = dp(6);
            glp.setMargins(m, m, m, m);
            grid.addView(tile, glp);
            panelButtons.add(tile);
        }
        root.addView(grid, margin());

        Button close = new Button(this);
        close.setText("Закрыть панель");
        close.setAllCaps(false);
        close.setOnClickListener(v -> hidePanel());
        root.addView(close, margin());
        panelButtons.add(close);

        WindowManager wm = getSystemService(WindowManager.class);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.CENTER;
        wm.addView(root, lp);
        panelView = root;
        applyPanelFocus();
        Log.d(TAG, "panel shown, tiles=" + panelButtons.size());
    }

    private void hidePanel() {
        if (panelView == null) return;
        WindowManager wm = getSystemService(WindowManager.class);
        try {
            wm.removeView(panelView);
        } catch (Exception ignored) {
            // Панель могла быть снята системой — удалять нечего.
        }
        panelView = null;
        panelButtons.clear();
        Log.d(TAG, "panel hidden");
    }

    /** Подсветка текущего тайла панели. */
    private void applyPanelFocus() {
        for (int i = 0; i < panelButtons.size(); i++) {
            panelButtons.get(i).setSelected(i == panelFocus);
        }
    }

    /** Сдвиг фокуса панели с клампом по краям. */
    private void movePanelFocus(int delta) {
        panelFocus = Math.max(0, Math.min(panelButtons.size() - 1, panelFocus + delta));
        applyPanelFocus();
    }

    /** Активация тайла под фокусом (последний в списке — «закрыть»). */
    private void activatePanelTile() {
        if (panelFocus < 0 || panelFocus >= panelButtons.size()) return;
        panelButtons.get(panelFocus).performClick();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private LinearLayout.LayoutParams margin() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        int m = dp(8);
        lp.setMargins(0, m, 0, m);
        return lp;
    }
}
