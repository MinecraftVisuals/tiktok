package chunkchanger;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

public class ChunkChanger implements ModInitializer {
    private static final Set<String> DENIED = Set.of("air", "cave_air", "void_air", "command_block",
        "chain_command_block", "repeating_command_block", "structure_block", "jigsaw", "barrier",
        "end_portal", "end_gateway", "nether_portal");
    private final Properties cfg = new Properties();
    private ServerSocket socket;
    private String token;
    private Identifier pending;
    private ServerLevel undoLevel;
    private Map<BlockPos, BlockState> undo;

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTED.register(this::start);
        ServerLifecycleEvents.SERVER_STOPPING.register(s -> {
            try { if (socket != null) socket.close(); } catch (IOException ignored) {}
            pending = null; undo = null; undoLevel = null;
        });
        CommandRegistrationCallback.EVENT.register((d, access, env) -> d.register(
            Commands.literal("chunkchanger")
                .then(Commands.literal("confirm").executes(c -> command(c.getSource(), "confirm")))
                .then(Commands.literal("cancel").executes(c -> command(c.getSource(), "cancel")))
                .then(Commands.literal("undo").executes(c -> command(c.getSource(), "undo")))));
    }

    private void start(MinecraftServer server) {
        try {
            Path file = FabricLoader.getInstance().getConfigDir().resolve("chunkchanger.properties");
            cfg.putAll(Map.of("confirm", "true", "airPocket", "true", "minY", "-64", "maxY", "319", "player", ""));
            if (Files.exists(file)) try (var in = Files.newInputStream(file)) { cfg.load(in); }
            else try (var out = Files.newOutputStream(file)) { cfg.store(out, "TikTok Chunk Changer"); }
            Path t = Path.of(System.getProperty("user.home"), ".tiktokchunkchanger", "token");
            Files.createDirectories(t.getParent());
            if (!Files.exists(t)) {
                byte[] b = new byte[32];
                new SecureRandom().nextBytes(b);
                Files.writeString(t, HexFormat.of().formatHex(b));
            }
            token = Files.readString(t).trim();
            socket = new ServerSocket(25599, 4, InetAddress.getByName("127.0.0.1"));
            ServerSocket mine = socket;
            Thread thread = new Thread(() -> listen(server, mine), "chunkchanger");
            thread.setDaemon(true);
            thread.start();
        } catch (IOException e) {
            System.err.println("[ChunkChanger] Could not start: " + e);
        }
    }

    private void listen(MinecraftServer server, ServerSocket mine) {
        while (!mine.isClosed()) {
            try (Socket s = mine.accept()) {
                s.setSoTimeout(3000);
                var in = new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8);
                StringBuilder line = new StringBuilder();
                for (int c; (c = in.read()) != -1 && c != '\n' && line.length() < 300; ) line.append((char) c);
                String reply = handle(server, line.toString().trim().split(" "));
                s.getOutputStream().write((reply + "\n").getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                if (!mine.isClosed()) System.err.println("[ChunkChanger] " + e);
            }
        }
    }

    private String handle(MinecraftServer server, String[] p) throws Exception {
        if (p.length < 2 || !MessageDigest.isEqual(p[0].getBytes(), token.getBytes())) return "ERR bad token";
        if (p[1].equals("BLOCKS"))
            return "OK " + BuiltInRegistries.BLOCK.keySet().stream().map(Identifier::toString).collect(Collectors.joining(","));
        if (!p[1].equals("PLACE") || p.length != 3) return "ERR unknown request";
        Identifier id = Identifier.tryParse(p[2]);
        if (id == null || !BuiltInRegistries.BLOCK.containsKey(id) || DENIED.contains(id.getPath())) return "ERR block not allowed";
        return server.submit(() -> {
            ServerPlayer player = target(server);
            if (player == null) return "ERR no player in the world";
            if (Boolean.parseBoolean(cfg.getProperty("confirm"))) {
                pending = id;
                say(player, "Chat picked " + id + ". Type /chunkchanger confirm or cancel");
                return "OK waiting for confirmation: " + id;
            }
            replace(player, id);
            return "OK placed " + id;
        }).get(10, TimeUnit.SECONDS);
    }

    private ServerPlayer target(MinecraftServer server) {
        String name = cfg.getProperty("player").trim();
        return server.getPlayerList().getPlayers().stream()
            .filter(p -> name.isEmpty() || p.getScoreboardName().equalsIgnoreCase(name))
            .findFirst().orElse(null);
    }

    private static void say(ServerPlayer p, String text) {
        p.sendSystemMessage(Component.literal(text));
    }

    private int command(CommandSourceStack source, String action) {
        ServerPlayer p = source.getPlayer();
        if (p == null || p != target(source.getServer())) return 0;
        if (action.equals("confirm") && pending != null) {
            replace(p, pending);
            pending = null;
        } else if (action.equals("cancel")) {
            pending = null;
            say(p, "Cancelled");
        } else if (action.equals("undo") && undo != null) {
            undo.forEach((pos, state) -> undoLevel.setBlock(pos, state, 18));
            undo = null;
            say(p, "Restored the last cube");
        } else say(p, "Nothing to " + action);
        return 1;
    }

    private void replace(ServerPlayer player, Identifier id) {
        ServerLevel level = (ServerLevel) player.level();
        BlockPos feet = player.blockPosition();
        int x0 = feet.getX() & ~15, y0 = feet.getY() & ~15, z0 = feet.getZ() & ~15;
        int low = Math.max(level.getMinY(), Integer.parseInt(cfg.getProperty("minY")));
        int high = Math.min(level.getMaxY(), Integer.parseInt(cfg.getProperty("maxY")));
        boolean pocket = Boolean.parseBoolean(cfg.getProperty("airPocket"));
        BlockState state = BuiltInRegistries.BLOCK.getValue(id).defaultBlockState();
        if (pocket) player.teleportTo(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5);
        undo = new LinkedHashMap<>();
        undoLevel = level;
        for (int x = x0; x < x0 + 16; x++)
            for (int y = Math.max(y0, low); y <= Math.min(y0 + 15, high); y++)
                for (int z = z0; z < z0 + 16; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    undo.put(pos, level.getBlockState(pos));
                    boolean air = pocket && x == feet.getX() && z == feet.getZ() && (y == feet.getY() || y == feet.getY() + 1);
                    level.setBlock(pos, air ? Blocks.AIR.defaultBlockState() : state, 18);
                }
        say(player, "TikTok chose " + id);
    }
}
