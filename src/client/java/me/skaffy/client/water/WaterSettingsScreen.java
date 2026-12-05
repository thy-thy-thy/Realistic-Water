package me.skaffy.client.water;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import me.skaffy.RealisticWater;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.TextColor;
import net.minecraft.util.FormattedCharSequence;
import org.jspecify.annotations.Nullable;

/**
 * The {@code /water} settings screen.
 *
 * <p>Layout: a category list on the left and the settings of the selected category on the right,
 * with a dedicated description panel below the settings. The description panel is the important
 * part - widget tooltips cannot word-wrap and were getting clipped off the screen, so every
 * description, performance cost and default value is word-wrapped and rendered inside the panel.
 */
public class WaterSettingsScreen extends Screen {
	private static String lastCategory = "";
	private static String lastSearch = "";
	private static boolean openPending;
	private static final AtomicLong VULKAN_DIRTY_EPOCH = new AtomicLong(1L);

	private static final int MARGIN = 8;
	private static final int PADDING = 6;
	private static final int ROW_HEIGHT = 22;
	private static final int WIDGET_HEIGHT = 18;
	private static final int PANEL_MAX_WIDTH = 560;
	private static final int CATEGORY_ROW = 16;
	private static final int CATEGORY_PANE_MIN = 112;
	private static final int CATEGORY_PANE_MAX = 168;
	private static final int DESCRIPTION_WIDTH = 224;
	private static final int FOOTER_HEIGHT = 20;
	private static final int TEXT_LINE = 9;

	private static final int COLOR_PANEL = 0xE610151C;
	private static final int COLOR_PANEL_EDGE = 0x9958A6FF;
	private static final int COLOR_INSET = 0xC80B0F15;
	private static final int COLOR_INSET_EDGE = 0x3358A6FF;
	private static final int COLOR_ROW_HOVER = 0x333F7FD0;
	private static final int COLOR_SELECTED = 0x2E58A6FF;
	private static final int COLOR_TEXT = 0xFFE6EDF3;
	private static final int COLOR_TEXT_DIM = 0xFF97A3B6;
	private static final int COLOR_TEXT_ACCENT = 0xFF58A6FF;
	private static final int COLOR_TEXT_WARN = 0xFFC9A24D;
	private static final int COLOR_GOOD = 0xFF9EE6A8;

	private static final Map<WaterSettingsInfo.Cost, Integer> COST_COLORS = Map.of(
		WaterSettingsInfo.Cost.NONE, 0xFF9AA7B8,
		WaterSettingsInfo.Cost.LOW, 0xFF7DFFA0,
		WaterSettingsInfo.Cost.MEDIUM, 0xFFFFE070,
		WaterSettingsInfo.Cost.HIGH, 0xFFFFA050,
		WaterSettingsInfo.Cost.EXTREME, 0xFFFF6060);

	private final @Nullable Screen lastScreen;
	private final String category;
	private final List<String> categories = WaterSettingsInfo.categories();
	private final List<SettingEntry> scrollEntries = new ArrayList<>();
	private final List<AbstractWidget> staticWidgets = new ArrayList<>();
	private final List<CategoryRow> categoryRows = new ArrayList<>();

	private @Nullable EditBox searchBox;
	private double scrollOffset;
	private int categoryScroll;
	private int hoveredIndex = -1;
	private boolean orbitingCamera;

	private int panelX;
	private int panelY;
	private int panelW;
	private int panelH;
	private int categoryX;
	private int categoryW;
	private int categoryTop;
	private int categoryBottom;
	private int settingsX;
	private int settingsW;
	private int settingsTop;
	private int settingsBottom;
	private int footerY;

	private record SettingEntry(String name, AbstractWidget widget) {}

	public WaterSettingsScreen(@Nullable Screen lastScreen, String category) {
		super(Component.translatable("realistic-water.settings.title"));
		this.lastScreen = lastScreen;
		this.category = this.categories.contains(category) ? category : this.categories.getFirst();
		lastCategory = this.category;
	}

	public static void openNextTick() {
		openPending = true;
	}

	public static long vulkanDirtyEpoch() {
		return VULKAN_DIRTY_EPOCH.get();
	}

	public static void tick(Minecraft mc) {
		me.skaffy.client.liquid.LiquidEditorScreen.tick(mc);
		if (openPending) {
			openPending = false;
			mc.gui.setScreen(new WaterSettingsScreen(mc.gui.screen(), lastCategory));
		}
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	protected void init() {
		this.staticWidgets.clear();
		this.hoveredIndex = -1;
		this.scrollOffset = 0.0;
		this.categoryScroll = 0;

		this.panelW = Math.min(this.width - MARGIN * 2, PANEL_MAX_WIDTH);
		this.panelH = this.height - MARGIN * 2;
		this.panelX = MARGIN;
		this.panelY = MARGIN;

		int contentTop = this.panelY + PADDING + TEXT_LINE + 6;
		this.footerY = this.panelY + this.panelH - PADDING - FOOTER_HEIGHT;
		int paneBottom = this.footerY - 4;

		this.categoryX = this.panelX + PADDING;
		this.categoryW = Math.clamp(this.panelW / 3, CATEGORY_PANE_MIN, CATEGORY_PANE_MAX);
		this.categoryTop = contentTop + TEXT_LINE + 3;
		this.categoryBottom = paneBottom;

		this.settingsX = this.categoryX + this.categoryW + 8;
		this.settingsW = this.panelX + this.panelW - PADDING - this.settingsX;

		EditBox search = new EditBox(this.font, this.settingsX, contentTop, this.settingsW, WIDGET_HEIGHT,
			Component.literal("Search"));
		search.setMaxLength(64);
		search.setValue(lastSearch);
		search.setHint(Component.literal("Search all settings...").withStyle(ChatFormatting.DARK_GRAY));
		search.setResponder(query -> {
			lastSearch = query;
			this.scrollOffset = 0.0;
			this.rebuildSettingList();
		});
		this.searchBox = search;
		this.staticWidgets.add(this.addRenderableWidget(search));

		this.settingsTop = contentTop + WIDGET_HEIGHT + 5 + TEXT_LINE + 3;
		this.settingsBottom = paneBottom - 4;

		// Category rows are real widgets, so clicking one goes through the normal widget dispatch
		// instead of a hand-written rectangle that could disagree with where the row is drawn.
		this.categoryRows.clear();
		for (String name : this.categories) {
			this.categoryRows.add(this.addWidget(new CategoryRow(name)));
		}
		this.layoutCategoryRows();

		// Footer buttons span the whole panel.
		int gap = 4;
		int buttonW = (this.panelW - PADDING * 2 - gap * 3) / 4;
		int buttonX = this.panelX + PADDING;

		Button reset = Button.builder(Component.translatable("realistic-water.settings.resetCategory"),
			button -> {
				this.resetCategory();
				this.minecraft.gui.setScreen(new WaterSettingsScreen(this.lastScreen, this.category));
			}).bounds(buttonX, this.footerY, buttonW, FOOTER_HEIGHT).build();
		reset.setTooltip(Tooltip.create(Component.translatable("realistic-water.settings.resetCategory.tooltip")));
		this.staticWidgets.add(this.addRenderableWidget(reset));

		Button resetAll = Button.builder(Component.translatable("realistic-water.settings.resetAll"), button ->
			this.minecraft.gui.setScreen(new ConfirmScreen(yes -> {
				if (yes) {
					this.resetEveryCategory();
				}
				this.minecraft.gui.setScreen(new WaterSettingsScreen(this.lastScreen, this.category));
			}, Component.translatable("realistic-water.settings.resetAll.confirm.title"),
				Component.translatable("realistic-water.settings.resetAll.confirm.body"),
				Component.translatable("realistic-water.settings.resetAll.confirm.yes"),
				CommonComponents.GUI_CANCEL)))
			.bounds(buttonX + (buttonW + gap), this.footerY, buttonW, FOOTER_HEIGHT).build();
		resetAll.setTooltip(Tooltip.create(Component.translatable("realistic-water.settings.resetAll.tooltip")));
		this.staticWidgets.add(this.addRenderableWidget(resetAll));

		Button liquids = Button.builder(Component.literal("Liquids..."),
			button -> this.minecraft.gui.setScreen(new me.skaffy.client.liquid.LiquidEditorScreen(
				() -> new WaterSettingsScreen(this.lastScreen, this.category))))
			.bounds(buttonX + (buttonW + gap) * 2, this.footerY, buttonW, FOOTER_HEIGHT).build();
		this.staticWidgets.add(this.addRenderableWidget(liquids));

		this.staticWidgets.add(this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> this.onClose())
			.bounds(buttonX + (buttonW + gap) * 3, this.footerY, buttonW, FOOTER_HEIGHT).build()));

		this.rebuildSettingList();
	}

	private void rebuildSettingList() {
		for (SettingEntry entry : this.scrollEntries) {
			this.removeWidget(entry.widget());
		}
		this.scrollEntries.clear();

		String query = lastSearch.trim().toLowerCase(Locale.ROOT);
		boolean searching = !query.isEmpty();

		List<String> targetNames = new ArrayList<>();
		if (searching) {
			for (String cat : this.categories) {
				for (String name : WaterSettingsInfo.names(cat)) {
					WaterSettingsInfo.Info info = WaterSettingsInfo.get(name);
					if (name.toLowerCase(Locale.ROOT).contains(query)
						|| info.label().toLowerCase(Locale.ROOT).contains(query)
						|| info.description().toLowerCase(Locale.ROOT).contains(query)) {
						targetNames.add(name);
					}
				}
			}
		} else {
			targetNames.addAll(WaterSettingsInfo.names(this.category));
		}

		for (String name : targetNames) {
			AbstractWidget widget = this.widget(WaterSettingsInfo.get(name));
			// Width minus room for the scrollbar gutter.
			widget.setWidth(this.settingsW - 6);
			this.addRenderableWidget(widget);
			this.scrollEntries.add(new SettingEntry(name, widget));
		}

		this.clampScroll();
		this.layoutScrollWidgets();
	}

	private int viewHeight() {
		return Math.max(1, this.settingsBottom - this.settingsTop);
	}

	private void clampScroll() {
		int content = this.scrollEntries.size() * ROW_HEIGHT;
		double maxScroll = Math.max(0, content - this.viewHeight());
		this.scrollOffset = Math.clamp(this.scrollOffset, 0.0, maxScroll);
	}

	private void clampCategoryScroll() {
		int content = this.categories.size() * CATEGORY_ROW;
		int view = Math.max(1, this.categoryBottom - this.categoryTop);
		this.categoryScroll = Math.clamp(this.categoryScroll, 0, Math.max(0, content - view));
	}

	private void layoutCategoryRows() {
		this.clampCategoryScroll();
		for (int i = 0; i < this.categoryRows.size(); i++) {
			CategoryRow row = this.categoryRows.get(i);
			int y = this.categoryTop + (i * CATEGORY_ROW) - this.categoryScroll;
			row.setX(this.categoryX);
			row.setY(y);
			row.setWidth(this.categoryW);
			row.visible = y + CATEGORY_ROW > this.categoryTop && y < this.categoryBottom;
		}
	}

	private void resetCategory() {
		for (String name : WaterSettingsInfo.names(this.category)) {
			try {
				WaterSettings.reset(name);
			} catch (ReflectiveOperationException | NumberFormatException e) {
				RealisticWater.LOGGER.warn("Couldn't reset {}", name, e);
			}
		}
		syncVulkanGlobals();
	}

	private void resetEveryCategory() {
		WaterSettings.resetAll();
		syncVulkanGlobals();
	}

	private void selectCategory(String name) {
		if (lastSearch.isEmpty() && name.equals(this.category)) {
			return;
		}
		lastSearch = "";
		this.minecraft.gui.setScreen(new WaterSettingsScreen(this.lastScreen, name));
	}

	private void layoutScrollWidgets() {
		int width = this.settingsW - 6;
		for (int i = 0; i < this.scrollEntries.size(); i++) {
			AbstractWidget widget = this.scrollEntries.get(i).widget();
			int y = this.settingsTop + (i * ROW_HEIGHT) - (int) this.scrollOffset;
			widget.setX(this.settingsX);
			widget.setY(y);
			widget.setWidth(width);
			widget.visible = y + WIDGET_HEIGHT > this.settingsTop && y < this.settingsBottom;
		}
	}

	// ---------------------------------------------------------------------------------------------
	// Input
	// ---------------------------------------------------------------------------------------------

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (this.inside(mouseX, mouseY, this.categoryX, this.categoryTop, this.categoryW, this.categoryBottom - this.categoryTop)) {
			this.categoryScroll -= (int) Math.round(scrollY * CATEGORY_ROW * 2);
			this.layoutCategoryRows();
			return true;
		}
		if (this.inside(mouseX, mouseY, this.settingsX, this.settingsTop, this.settingsW, this.viewHeight())) {
			this.scrollOffset -= scrollY * ROW_HEIGHT * 2;
			this.clampScroll();
			this.layoutScrollWidgets();
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		// Right-click outside the panel temporarily grabs the mouse so you can orbit the camera live.
		if (event.button() == 1 && event.x() > this.panelX + this.panelW && this.minecraft != null) {
			this.orbitingCamera = true;
			this.minecraft.mouseHandler.grabMouse();
			return true;
		}

		// Left-clicks reach the widgets through {@code super.mouseClicked}: the category rows are widgets
		// too, so selecting a category is a normal button press rather than a coordinate guess.

		// Middle-click a setting to reset just that setting.
		if (event.button() == 2
			&& this.inside(event.x(), event.y(), this.settingsX, this.settingsTop, this.settingsW, this.viewHeight())) {
			for (SettingEntry entry : this.scrollEntries) {
				AbstractWidget widget = entry.widget();
				if (widget.visible && widget.active && widget.isMouseOver(event.x(), event.y())) {
					try {
						WaterSettings.reset(entry.name());
						syncVulkanGlobals();
						this.rebuildSettingList();
					} catch (ReflectiveOperationException | NumberFormatException e) {
						RealisticWater.LOGGER.warn("Couldn't reset {}", entry.name(), e);
					}
					return true;
				}
			}
		}

		return super.mouseClicked(event, doubleClick);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		if (event.button() == 1 && this.orbitingCamera && this.minecraft != null) {
			this.orbitingCamera = false;
			this.minecraft.mouseHandler.releaseMouse();
			return true;
		}
		return super.mouseReleased(event);
	}

	// ---------------------------------------------------------------------------------------------
	// Rendering
	// ---------------------------------------------------------------------------------------------

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		if (this.orbitingCamera) {
			return;
		}

		graphics.fill(this.panelX, this.panelY, this.panelX + this.panelW, this.panelY + this.panelH, COLOR_PANEL);
		graphics.outline(this.panelX, this.panelY, this.panelW, this.panelH, COLOR_PANEL_EDGE);

		graphics.text(this.font, this.title.copy().withStyle(ChatFormatting.BOLD),
			this.panelX + PADDING, this.panelY + PADDING - 2, COLOR_TEXT);
		graphics.text(this.font, Component.literal("Hover a setting to read what it does"),
			this.panelX + this.panelW - PADDING - this.font.width("Hover a setting to read what it does"),
			this.panelY + PADDING - 2, COLOR_TEXT_DIM);

		this.drawCategoryList(graphics, mouseX, mouseY);
		this.drawSettingsList(graphics, mouseX, mouseY);

		for (AbstractWidget widget : this.staticWidgets) {
			widget.extractRenderState(graphics, mouseX, mouseY, partialTick);
		}

		this.drawDescriptionCard(graphics, mouseX, mouseY);
	}

	private void drawCategoryList(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		graphics.text(this.font, Component.literal("Category").withStyle(ChatFormatting.BOLD),
			this.categoryX, this.categoryTop - TEXT_LINE - 3, COLOR_TEXT_ACCENT);

		int view = Math.max(1, this.categoryBottom - this.categoryTop);
		this.layoutCategoryRows();
		graphics.enableScissor(this.categoryX, this.categoryTop, this.categoryX + this.categoryW, this.categoryBottom);
		for (CategoryRow row : this.categoryRows) {
			if (row.visible) {
				row.extractRenderState(graphics, mouseX, mouseY, 0.0F);
			}
		}
		graphics.disableScissor();
		this.drawScrollbar(graphics, this.categoryX + this.categoryW + 1, this.categoryTop, view,
			this.categories.size() * CATEGORY_ROW, this.categoryScroll);
	}

	private void drawSettingsList(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		boolean searching = !lastSearch.trim().isEmpty();
		String title = searching
			? "Search results (" + this.scrollEntries.size() + ")"
			: this.category + " (" + this.scrollEntries.size() + ")";
		graphics.text(this.font, Component.literal(fit(this.font, title, this.settingsW - 4)),
			this.settingsX, this.settingsTop - TEXT_LINE - 3, COLOR_TEXT_ACCENT);

		int view = this.viewHeight();
		graphics.enableScissor(this.settingsX, this.settingsTop, this.settingsX + this.settingsW, this.settingsBottom);
		this.hoveredIndex = -1;
		for (int i = 0; i < this.scrollEntries.size(); i++) {
			SettingEntry entry = this.scrollEntries.get(i);
			AbstractWidget widget = entry.widget();
			int y = this.settingsTop + (i * ROW_HEIGHT) - (int) this.scrollOffset;
			if (y + ROW_HEIGHT < this.settingsTop || y > this.settingsBottom) {
				widget.visible = false;
				continue;
			}
			widget.visible = true;
			if (this.inside(mouseX, mouseY, this.settingsX, y, this.settingsW - 6, ROW_HEIGHT)) {
				this.hoveredIndex = i;
				graphics.fill(this.settingsX, y, this.settingsX + this.settingsW - 6, y + ROW_HEIGHT, COLOR_ROW_HOVER);
			}
		}
		for (SettingEntry entry : this.scrollEntries) {
			AbstractWidget widget = entry.widget();
			if (widget.visible) {
				widget.extractRenderState(graphics, mouseX, mouseY, 0.0F);
			}
		}
		graphics.disableScissor();
		this.drawScrollbar(graphics, this.settingsX + this.settingsW - 3, this.settingsTop, view,
			this.scrollEntries.size() * ROW_HEIGHT, (int) this.scrollOffset);
	}

	private void drawDescriptionCard(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		WaterSettingsInfo.Info info = this.hoveredIndex >= 0 && this.hoveredIndex < this.scrollEntries.size()
			? WaterSettingsInfo.get(this.scrollEntries.get(this.hoveredIndex).name())
			: null;
		if (info == null) {
			return;
		}

		int cardWidth = Math.min(DESCRIPTION_WIDTH, this.width - 16);
		int textWidth = cardWidth - PADDING * 2;
		List<FormattedCharSequence> description = this.font.split(Component.literal(info.description()), textWidth);
		List<FormattedCharSequence> note = info.costNote() == null || info.costNote().isEmpty()
			? List.of()
			: this.font.split(Component.literal(info.costNote()), textWidth);

		int height = PADDING + 22 + description.size() * TEXT_LINE + PADDING;
		if (!note.isEmpty()) {
			height += 3 + note.size() * TEXT_LINE;
		}

		// Position next to the cursor, flipping/clamping so the card always stays fully on screen.
		int x = mouseX + 12;
		if (x + cardWidth > this.width - MARGIN) {
			x = mouseX - cardWidth - 12;
		}
		x = Math.clamp(x, MARGIN, Math.max(MARGIN, this.width - MARGIN - cardWidth));
		int y = mouseY + 12;
		if (y + height > this.height - MARGIN) {
			y = mouseY - height - 12;
		}
		y = Math.clamp(y, MARGIN, Math.max(MARGIN, this.height - MARGIN - height));

		graphics.fill(x, y, x + cardWidth, y + height, 0xF210151C);
		graphics.outline(x, y, cardWidth, height, COLOR_PANEL_EDGE);

		int textX = x + PADDING;
		int textY = y + PADDING - 1;
		graphics.text(this.font, Component.literal(info.label()).withStyle(ChatFormatting.BOLD), textX, textY,
			COST_COLORS.getOrDefault(info.cost(), COLOR_TEXT));
		String meta = "Cost: " + info.cost().label + "    Default: " + defaultLabel(info);
		graphics.text(this.font, Component.literal(fit(this.font, meta, textWidth)), textX, textY + 11, COLOR_TEXT_DIM);

		int lineY = textY + 23;
		for (FormattedCharSequence line : description) {
			graphics.text(this.font, line, textX, lineY, COLOR_TEXT);
			lineY += TEXT_LINE;
		}
		if (!note.isEmpty()) {
			lineY += 3;
			for (FormattedCharSequence line : note) {
				graphics.text(this.font, line, textX, lineY, COLOR_TEXT_WARN);
				lineY += TEXT_LINE;
			}
		}
	}
	private void drawScrollbar(GuiGraphicsExtractor graphics, int x, int top, int view, int content, int offset) {
		if (content <= view) {
			return;
		}
		int trackX = x;
		int thumbHeight = Math.max(14, (int) ((double) view * view / content));
		double maxScroll = Math.max(1, content - view);
		int thumbY = top + (int) ((offset / maxScroll) * (view - thumbHeight));
		graphics.fill(trackX, top, trackX + 2, top + view, 0x33FFFFFF);
		graphics.fill(trackX, thumbY, trackX + 2, thumbY + thumbHeight, 0xAA58A6FF);
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		// Intentionally empty: keeps the live water background visible around the panel.
	}

	@Override
	public void onClose() {
		if (this.orbitingCamera && this.minecraft != null) {
			this.minecraft.mouseHandler.releaseMouse();
			this.orbitingCamera = false;
		}
		if (this.minecraft != null) {
			this.minecraft.gui.setScreen(this.lastScreen);
		}
	}

	@Override
	public void removed() {
		super.removed();
		WaterSettings.save();
	}

	private boolean inside(double x, double y, int left, int top, int width, int height) {
		return x >= left && x < left + width && y >= top && y < top + height;
	}

	// ---------------------------------------------------------------------------------------------
	// Widgets
	// ---------------------------------------------------------------------------------------------

	private AbstractWidget widget(WaterSettingsInfo.Info info) {
		AbstractWidget widget = switch (info.kind()) {
			case NUMBER, INTEGER -> new SettingSlider(info);
			case SWITCH -> CycleButton.onOffBuilder(Boolean.parseBoolean(value(info.name())))
				.create(Component.literal(info.label()), (button, on) -> set(info.name(), on.toString()));
			case TEXT -> {
				EditBox box = new EditBox(this.font, this.settingsW - 6, WIDGET_HEIGHT, Component.literal(info.label()));
				box.setMaxLength(1024);
				box.setValue(value(info.name()));
				box.setHint(Component.literal(fit(this.font, info.label(), this.settingsW - 18))
					.withStyle(ChatFormatting.DARK_GRAY));
				box.setResponder(text -> set(info.name(), text.isEmpty() ? "-" : text));
				yield box;
			}
			case CHOICE -> {
				List<String> options = WaterSettingsInfo.choices(info.name());
				int current = Math.clamp(parseInt(value(info.name())), 0, Math.max(0, options.size() - 1));
				yield CycleButton.<String>builder(Component::literal,
						options.isEmpty() ? "" : options.get(current))
					.withValues(options)
					.create(Component.literal(info.label()), (button, picked) -> {
						set(info.name(), String.valueOf(options.indexOf(picked)));
						if ("performanceMode".equals(info.name())) {
							this.minecraft.gui.setScreen(new WaterSettingsScreen(this.lastScreen, this.category));
						}
					});
			}
			default -> new SettingSlider(info);
		};
		if (PerformanceMode.overrides(info.name())) {
			widget.active = false;
		}
		return widget;
	}

	private static int parseInt(String value) {
		try {
			return Integer.parseInt(value);
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	private static String value(String name) {
		try {
			return WaterSettings.get(name);
		} catch (ReflectiveOperationException e) {
			return "";
		}
	}

	private static void set(String name, String value) {
		try {
			WaterSettings.set(name, value);
			syncVulkanGlobals();
		} catch (ReflectiveOperationException | NumberFormatException e) {
			RealisticWater.LOGGER.warn("Couldn't set {} to {}", name, value, e);
		}
	}

	private static void syncVulkanGlobals() {
		VULKAN_DIRTY_EPOCH.incrementAndGet();
	}

	private static String defaultLabel(WaterSettingsInfo.Info info) {
		String def = WaterSettings.defaultValue(info.name());
		if (info.kind() == WaterSettingsInfo.Kind.CHOICE) {
			List<String> options = WaterSettingsInfo.choices(info.name());
			int index = Math.clamp(parseInt(def), 0, Math.max(0, options.size() - 1));
			return options.isEmpty() ? def : options.get(index);
		}
		return def.isEmpty() ? "(empty)" : def;
	}

	/** Truncates text to {@code width} pixels, appending a unicode ellipsis when it had to cut. */
	private static String fit(net.minecraft.client.gui.Font font, String text, int width) {
		if (font.width(text) <= width) {
			return text;
		}
		String cut = font.plainSubstrByWidth(text, Math.max(0, width - font.width("...")));
		return cut + "...";
	}

	// ---------------------------------------------------------------------------------------------
	// Shared helpers (also used by the Sodium menu)
	// ---------------------------------------------------------------------------------------------

	/**
	 * Multi-line tooltip for the Sodium options menu. Lines are word-wrapped here because tooltips do
	 * not wrap on their own and long descriptions used to be clipped off the screen.
	 */
	public static Component tooltip(WaterSettingsInfo.Info info) {
		MutableComponent out = Component.empty();
		out.append(Component.literal(info.label()).withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD));
		out.append(Component.literal("\n/water set " + info.name() + "  (Middle-Click to reset)")
			.withStyle(ChatFormatting.DARK_GRAY));
		for (String line : wrap(info.description(), 52)) {
			out.append(Component.literal("\n" + line).withStyle(ChatFormatting.GRAY));
		}
		out.append(Component.literal("\nPerformance cost: " + info.cost().label)
			.withStyle(style -> style.withColor(TextColor.fromRgb(COST_COLORS.getOrDefault(info.cost(), 0xFF9AA7B8)))));
		if (info.costNote() != null && !info.costNote().isEmpty()) {
			for (String line : wrap(info.costNote(), 52)) {
				out.append(Component.literal("\n" + line).withStyle(ChatFormatting.DARK_GRAY));
			}
		}
		out.append(Component.literal("\nDefault: " + defaultLabel(info)).withStyle(ChatFormatting.DARK_GRAY));
		if (PerformanceMode.overrides(info.name())) {
			out.append(Component.literal("\n\nLocked by Performance mode (" + PerformanceMode.label(PerformanceMode.mode())
				+ "). Your value " + PerformanceMode.userValue(info.name()) + " comes back when Performance mode is Off.")
				.withStyle(ChatFormatting.YELLOW));
		}
		return out;
	}

	private static List<String> wrap(String text, int width) {
		List<String> lines = new ArrayList<>();
		StringBuilder line = new StringBuilder();
		for (String word : text.split(" ")) {
			if (line.length() > 0 && line.length() + 1 + word.length() > width) {
				lines.add(line.toString());
				line.setLength(0);
			}
			if (line.length() > 0) {
				line.append(' ');
			}
			line.append(word);
		}
		if (line.length() > 0) {
			lines.add(line.toString());
		}
		return lines;
	}

	public static String format(WaterSettingsInfo.Info info, double value) {
		if (info.kind() == WaterSettingsInfo.Kind.INTEGER) {
			return String.valueOf(Math.round(value));
		}
		int decimals = info.step() > 0 ? Math.clamp((int) Math.ceil(-Math.log10(info.step()) - 1e-9), 0, 6) : 3;
		String out = String.format(Locale.ROOT, "%." + decimals + "f", value);
		if (out.contains(".")) {
			out = out.replaceAll("0+$", "").replaceAll("[.]$", "");
		}
		return out;
	}

	// ---------------------------------------------------------------------------------------------
	// Slider widget with a short, readable message (the description lives in the description panel)
	// ---------------------------------------------------------------------------------------------

	private static final class SettingSlider extends AbstractSliderButton {
		private final WaterSettingsInfo.Info info;

		SettingSlider(WaterSettingsInfo.Info info) {
			super(0, 0, 160, WIDGET_HEIGHT, Component.empty(), position(info));
			this.info = info;
			this.updateMessage();
		}

		private static double position(WaterSettingsInfo.Info info) {
			double span = info.max() - info.min();
			if (span <= 0.0) {
				return 0.0;
			}
			try {
				return Math.clamp((Double.parseDouble(value(info.name())) - info.min()) / span, 0.0, 1.0);
			} catch (NumberFormatException e) {
				return 0.0;
			}
		}

		private double picked() {
			double v = this.info.min() + this.value * (this.info.max() - this.info.min());
			if (this.info.step() > 0.0) {
				v = this.info.min() + Math.round((v - this.info.min()) / this.info.step()) * this.info.step();
			}
			return Math.clamp(v, this.info.min(), this.info.max());
		}

		@Override
		protected void updateMessage() {
			WaterSettingsInfo.Info info = this.info;
			String text = info.label() + ": " + format(info, this.picked());
			this.setMessage(Component.literal(fit(Minecraft.getInstance().font, text, Math.max(40, this.width - 12))));
		}

		@Override
		protected void applyValue() {
			set(this.info.name(), format(this.info, this.picked()));
		}
	}

	/**
	 * A row of the category pane. It is a widget rather than painted text so that a left-click lands
	 * through Minecraft's own widget dispatch, and keyboard navigation can reach the categories too.
	 */
	private final class CategoryRow extends AbstractWidget {
		private final String name;

		CategoryRow(String name) {
			super(WaterSettingsScreen.this.categoryX, WaterSettingsScreen.this.categoryTop,
				WaterSettingsScreen.this.categoryW, CATEGORY_ROW, Component.literal(name));
			this.name = name;
		}

		@Override
		protected void extractWidgetRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
			boolean searching = !lastSearch.trim().isEmpty();
			boolean selected = !searching && this.name.equals(WaterSettingsScreen.this.category);
			int x = this.getX();
			int y = this.getY();
			int bottom = y + CATEGORY_ROW - 1;
			if (this.isHovered()) {
				graphics.fill(x, y, x + this.getWidth(), bottom, COLOR_ROW_HOVER);
			} else if (selected) {
				graphics.fill(x, y, x + this.getWidth(), bottom, COLOR_SELECTED);
			}
			int color = selected ? COLOR_TEXT_ACCENT : (searching ? COLOR_TEXT_DIM : COLOR_TEXT);
			graphics.text(WaterSettingsScreen.this.font,
				Component.literal(fit(WaterSettingsScreen.this.font, this.name, this.getWidth() - 8)), x + 5, y + 4, color);
		}

		@Override
		public boolean isMouseOver(double mouseX, double mouseY) {
			return this.visible && super.isMouseOver(mouseX, mouseY);
		}

		@Override
		public void onClick(MouseButtonEvent event, boolean doubleClick) {
			selectCategory(this.name);
		}

		@Override
		protected void updateWidgetNarration(NarrationElementOutput output) {
			this.defaultButtonNarrationText(output);
		}
	}
}
