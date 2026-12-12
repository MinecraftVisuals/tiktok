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
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

public class ChunkChanger implements ModInitializer {
    private static final Set<String> DENIED = Set.of("air", "cave_air", "void_air", "command_block",
        "chain_command_block", "repeating_command_block", "structure_block", "jigsaw", "barrier",
        "end_portal", "end_gateway", "nether_portal");
    private final Properties cfg = new Properties();
    private ServerSocket socket;
    private String token;
    private ServerLevel undoLevel;
    private Map<BlockPos, BlockState> undo;

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTED.register(this::start);
        ServerLifecycleEvents.SERVER_STOPPING.register(s -> {
            try { if (socket != null) socket.close(); } catch (IOException ignored) {}
            undo = null; undoLevel = null;
        });
        CommandRegistrationCallback.EVENT.register((d, access, env) -> d.register(
            Commands.literal("chunkchanger")
                .then(Commands.literal("undo").executes(c -> undo(c.getSource())))));
    }

    private void start(MinecraftServer server) {
        try {
            Path file = FabricLoader.getInstance().getConfigDir().resolve("chunkchanger.properties");
            cfg.putAll(Map.of("minY", "-64", "maxY", "319", "player", ""));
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

    private int undo(CommandSourceStack source) {
        ServerPlayer p = source.getPlayer();
        if (p == null || p != target(source.getServer()) || undo == null) return 0;
        undo.forEach((pos, state) -> undoLevel.setBlock(pos, state, 18));
        undo = null;
        return 1;
    }

    private void replace(ServerPlayer player, Identifier id) {
        ServerLevel level = (ServerLevel) player.level();
        BlockPos feet = player.blockPosition();
        int low = Math.max(level.getMinY(), Integer.parseInt(cfg.getProperty("minY")));
        int high = Math.min(level.getMaxY(), Integer.parseInt(cfg.getProperty("maxY")));
        BlockState state = BuiltInRegistries.BLOCK.getValue(id).defaultBlockState();
        undo = new LinkedHashMap<>();
        undoLevel = level;
        for (BlockPos next : BlockPos.betweenClosed(feet.offset(-8, -8, -8), feet.offset(7, 7, 7))) {
            BlockPos pos = next.immutable();
            if (pos.getY() < low || pos.getY() > high) continue;
            BlockState old = level.getBlockState(pos);
            if (old.isAir() || player.getBoundingBox().intersects(new AABB(pos))) continue;
            undo.put(pos, old);
            level.setBlock(pos, state, 18);
        }
    }
}
