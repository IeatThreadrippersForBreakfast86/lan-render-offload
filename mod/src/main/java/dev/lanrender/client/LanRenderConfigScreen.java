package dev.lanrender.client;

import dev.lanrender.LanRenderConfig;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.OptionsList;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.loading.FMLPaths;

import java.util.function.Consumer;

/**
 * Config screen for the NeoForge Mods menu. It edits the same
 * config/lanrender.json fields that LanRenderConfig loads at startup.
 */
public final class LanRenderConfigScreen extends OptionsSubScreen {
    private static final int WIDGET_WIDTH = 150;
    private static final int STATUS_COLOR = 0xFF5555;

    private final LanRenderConfig config;
    private StringWidget statusWidget;
    private EditBox hostBox;
    private EditBox portBox;
    private EditBox tokenBox;
    private EditBox connectTimeoutBox;
    private EditBox requestTimeoutBox;
    private EditBox autoReconnectBox;
    private EditBox uploadBudgetBox;
    private EditBox immediateMinVerticesBox;
    private EditBox chunkyRadiusBox;

    public LanRenderConfigScreen(Screen lastScreen, Options options) {
        super(lastScreen, options, Component.literal("LAN Render Offload Settings"));
        this.config = LanRenderConfig.read(FMLPaths.CONFIGDIR.get());
        // Reserve room for the status line above the footer buttons.
        this.layout.setFooterHeight(52);
    }

    @Override
    protected void addOptions() {
        this.list.addSmall(header("Connection"), null);
        this.list.addSmall(
                toggle("Offload", "Use the Windows 11 receiver on the LAN. Off turns on the local terrain engine.",
                        this.config.enabled, value -> this.config.enabled = value),
                toggle("Fail open", "Draw terrain locally when the receiver is missing or a draw fails.",
                        this.config.failOpen, value -> this.config.failOpen = value));
        this.hostBox = edit("Receiver host", this.config.receiverHost, 253,
                "IP address or name of the Windows 11 PC, for example 192.168.1.50.");
        addEditRow("Host", this.hostBox);
        this.portBox = numberEdit("Receiver port", this.config.receiverPort, 5,
                "TCP port of the render receiver. Default: 25570.");
        addEditRow("Port", this.portBox);
        this.tokenBox = edit("Receiver token", this.config.token, 128,
                "Must match the token in START-HERE.bat or the receiver command.");
        addEditRow("Token", this.tokenBox);
        this.connectTimeoutBox = numberEdit("Connect timeout ms", this.config.connectTimeoutMs, 7,
                "Time limit for one connection attempt, in milliseconds.");
        addEditRow("Connect ms", this.connectTimeoutBox);
        this.requestTimeoutBox = numberEdit("Request timeout ms", this.config.requestTimeoutMs, 7,
                "Time limit for one render request, in milliseconds.");
        addEditRow("Request ms", this.requestTimeoutBox);
        this.autoReconnectBox = numberEdit("Reconnect delay ms", this.config.autoReconnectMs, 7,
                "Wait time between connection attempts, in milliseconds.");
        addEditRow("Reconnect ms", this.autoReconnectBox);
        this.list.addSmall(
                toggle("Compress requests", "Compress mesh uploads sent to the receiver.",
                        this.config.compression, value -> this.config.compression = value),
                toggle("Compress replies", "Compress returned meshes. Turn off on a fast wired LAN if the A8 CPU is the limit.",
                        this.config.responseCompression, value -> this.config.responseCompression = value));

        this.list.addSmall(header("Local terrain (offload off)"), null);
        this.list.addSmall(
                toggle("Local optimizations", "Use LanRender local rendering optimizations when offload is off.",
                        this.config.localOptimizations, value -> this.config.localOptimizations = value),
                toggle("Local batching", "Use the compact batched local terrain renderer.",
                        this.config.localTerrainBatching, value -> this.config.localTerrainBatching = value));
        this.list.addSmall(
                terrainEngineButton(),
                toggle("A/B timing", "Local mode only: alternate custom and stock terrain for 10 seconds each.",
                        this.config.abTiming, value -> this.config.abTiming = value));
        this.list.addSmall(
                toggle("Background throttle", "Pause world drawing while the game window has no focus.",
                        this.config.backgroundThrottle, value -> this.config.backgroundThrottle = value),
                toggle("Adaptive upload", "Reduce terrain upload work when frame time rises.",
                        this.config.adaptiveUploadBudget, value -> this.config.adaptiveUploadBudget = value));
        this.uploadBudgetBox = numberEdit("Upload budget KiB", this.config.uploadBudgetKiB, 5,
                "Base compact terrain bytes uploaded to GPU pages per frame, in KiB. Default: 2048.");
        addEditRow("Upload KiB", this.uploadBudgetBox);
        this.immediateMinVerticesBox = numberEdit("Immediate min vertices", this.config.immediateMinVertices, 7,
                "Immediate draws below this vertex count stay on the local GPU.");
        addEditRow("Immediate min", this.immediateMinVerticesBox);
        this.list.addSmall(header("New world Chunky pre-generation"), null);
        this.list.addSmall(
                toggle("Auto pre-generate", "When you create a new world, run Chunky around spawn and keep a cover screen up until it finishes. Needs the Chunky mod.",
                        this.config.chunkyAutoPregen, value -> this.config.chunkyAutoPregen = value),
                null);
        this.chunkyRadiusBox = numberEdit("Chunky radius blocks", this.config.chunkyAutoRadius, 5,
                "Radius in blocks around spawn for automatic pre-generation. Default: 500.");
        addEditRow("Chunky radius", this.chunkyRadiusBox);
        this.list.addSmall(info("Launch flags -Dlanrender.* override host, port, token and enabled."), null);
    }

    private StringWidget header(String text) {
        return new StringWidget(310, 14, Component.literal(text), this.font).alignLeft();
    }

    private StringWidget info(String text) {
        return new StringWidget(310, 12, Component.literal(text), this.font).alignLeft();
    }

    private CycleButton<Boolean> toggle(String label, String tooltip, boolean value, Consumer<Boolean> setter) {
        return CycleButton.onOffBuilder(value)
                .withTooltip(ignored -> Tooltip.create(Component.literal(tooltip)))
                .create(Component.literal(label), (button, newValue) -> setter.accept(newValue));
    }

    private CycleButton<String> terrainEngineButton() {
        return CycleButton.<String>builder(value -> Component.literal(
                        LanRenderConfig.ENGINE_CLASSIC.equals(value) ? "Classic" : "Arena"))
                .withValues(LanRenderConfig.ENGINE_ARENA, LanRenderConfig.ENGINE_CLASSIC)
                .withInitialValue(this.config.terrainEngine)
                .withTooltip(value -> Tooltip.create(Component.literal(
                        "Arena is the default 16-byte local renderer. Classic uses 20-byte pages.")))
                .create(Component.literal("Terrain engine"), (button, value) -> this.config.terrainEngine = value);
    }

    private EditBox edit(String name, String value, int maxLength, String tooltip) {
        EditBox box = new EditBox(this.font, 0, 0, WIDGET_WIDTH, 20, Component.literal(name));
        box.setMaxLength(maxLength);
        box.setValue(value == null ? "" : value);
        box.setTooltip(Tooltip.create(Component.literal(tooltip)));
        return box;
    }

    private EditBox numberEdit(String name, int value, int maxLength, String tooltip) {
        EditBox box = edit(name, Integer.toString(value), maxLength, tooltip);
        box.setFilter(text -> text.isEmpty() || text.matches("[0-9]+"));
        return box;
    }

    private void addEditRow(String label, EditBox box) {
        StringWidget name = new StringWidget(WIDGET_WIDTH, 20, Component.literal(label), this.font).alignLeft();
        this.list.addSmall(name, box);
    }

    @Override
    protected void addFooter() {
        this.statusWidget = new StringWidget(310, 12, Component.empty(), this.font).alignCenter();
        this.statusWidget.setColor(STATUS_COLOR);
        LinearLayout buttons = LinearLayout.horizontal().spacing(8);
        buttons.addChild(Button.builder(CommonComponents.GUI_CANCEL, button -> this.onClose()).width(WIDGET_WIDTH).build());
        buttons.addChild(Button.builder(Component.literal("Save"), button -> this.save()).width(WIDGET_WIDTH).build());
        LinearLayout footer = LinearLayout.vertical().spacing(4);
        footer.addChild(this.statusWidget);
        footer.addChild(buttons);
        this.layout.addToFooter(footer);
    }

    private void save() {
        String host = this.hostBox.getValue().trim();
        if (host.isEmpty() || !host.matches("[A-Za-z0-9.:_-]{1,253}")) {
            showStatus("Enter a valid receiver host.");
            return;
        }
        Integer port = parse(this.portBox, 1, 65535);
        if (port == null) {
            showStatus("Port must be 1 to 65535.");
            return;
        }
        String token = this.tokenBox.getValue().trim();
        if (this.config.enabled && (token.isEmpty() || !token.matches("[A-Za-z0-9._-]{1,128}"))) {
            showStatus("Token must be 1 to 128 letters, digits, '.', '_' or '-'.");
            return;
        }
        Integer connectTimeout = parse(this.connectTimeoutBox, 50, 3_600_000);
        if (connectTimeout == null) {
            showStatus("Connect timeout must be 50 to 3600000 ms.");
            return;
        }
        Integer requestTimeout = parse(this.requestTimeoutBox, 100, 3_600_000);
        if (requestTimeout == null) {
            showStatus("Request timeout must be 100 to 3600000 ms.");
            return;
        }
        Integer autoReconnect = parse(this.autoReconnectBox, 100, 3_600_000);
        if (autoReconnect == null) {
            showStatus("Reconnect delay must be 100 to 3600000 ms.");
            return;
        }
        Integer uploadBudget = parse(this.uploadBudgetBox, 64, 65536);
        if (uploadBudget == null) {
            showStatus("Upload budget must be 64 to 65536 KiB.");
            return;
        }
        Integer immediateMinVertices = parse(this.immediateMinVerticesBox, 0, 1_000_000);
        if (immediateMinVertices == null) {
            showStatus("Immediate min must be 0 to 1000000 vertices.");
            return;
        }
        Integer chunkyRadius = parse(this.chunkyRadiusBox, 16, 30000);
        if (chunkyRadius == null) {
            showStatus("Chunky radius must be 16 to 30000 blocks.");
            return;
        }

        this.config.receiverHost = host;
        this.config.receiverPort = port;
        this.config.token = token;
        this.config.connectTimeoutMs = connectTimeout;
        this.config.requestTimeoutMs = requestTimeout;
        this.config.autoReconnectMs = autoReconnect;
        this.config.uploadBudgetKiB = uploadBudget;
        this.config.immediateMinVertices = immediateMinVertices;
        this.config.chunkyAutoRadius = chunkyRadius;

        if (!LanRenderConfig.save(FMLPaths.CONFIGDIR.get(), this.config)) {
            showStatus("Could not write config/lanrender.json.");
            return;
        }
        LanRenderClient.reloadConfig();
        this.minecraft.setScreen(this.lastScreen);
    }

    private static Integer parse(EditBox box, int min, int max) {
        try {
            int value = Integer.parseInt(box.getValue().trim());
            if (value < min || value > max) {
                return null;
            }
            return value;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void showStatus(String message) {
        if (this.statusWidget != null) {
            this.statusWidget.setMessage(Component.literal(message));
        }
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.lastScreen);
    }
}
