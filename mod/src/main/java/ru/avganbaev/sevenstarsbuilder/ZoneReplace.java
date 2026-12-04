package ru.avganbaev.sevenstarsbuilder;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Отдельный инструмент: замена одного блока другим внутри выделенной зоны.
 * Свои точки (zone1/zone2), своя очередь команд и свой неймспейс /sbr —
 * с постройками, призраком и /sb не пересекается.
 */
public final class ZoneReplace {
    private static final int MAX_FILL = 32768;
    private static final int MAX_ZONE = 4_000_000;
    private static final Pattern BLOCK = Pattern.compile("[a-z0-9_.:/-]+(\\[[a-z0-9_=,]*\\])?");

    private static BlockPos pos1, pos2;
    private static final Deque<String> QUEUE = new ArrayDeque<>();
    private static int total, sent;

    private ZoneReplace() {}

    /** Идёт ли сейчас замена. */
    static boolean busy() { return !QUEUE.isEmpty(); }

    /** Сброс при смене мира: очередь и точки больше не действительны. */
    static void reset() {
        QUEUE.clear();
        pos1 = pos2 = null;
        total = sent = 0;
    }

    static LiteralArgumentBuilder<CommandSourceStack> tree() {
        return Commands.literal("sbr")
                .then(point("pos1", 1))
                .then(point("pos2", 2))
                .then(Commands.literal("info").executes(c -> { info(); return 1; }))
                .then(Commands.literal("cancel").executes(c -> { cancel(); return 1; }))
                .then(Commands.literal("replace")
                        .then(Commands.argument("from", StringArgumentType.string())
                                .then(Commands.argument("to", StringArgumentType.string())
                                        .executes(c -> {
                                            replace(StringArgumentType.getString(c, "from"),
                                                    StringArgumentType.getString(c, "to"));
                                            return 1;
                                        }))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> point(String name, int which) {
        return Commands.literal(name)
                .executes(c -> { setPos(which, null); return 1; })
                .then(Commands.argument("x", IntegerArgumentType.integer())
                        .then(Commands.argument("y", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .executes(c -> {
                                            setPos(which, new BlockPos(
                                                    IntegerArgumentType.getInteger(c, "x"),
                                                    IntegerArgumentType.getInteger(c, "y"),
                                                    IntegerArgumentType.getInteger(c, "z")));
                                            return 1;
                                        }))));
    }

    private static void setPos(int which, BlockPos p) {
        if (p == null) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null) return;
            HitResult hit = mc.player.pick(80.0D, 1.0F, false);
            if (hit.getType() != HitResult.Type.BLOCK) {
                SevenStarsBuilder.msg("Наведи прицел на блок", true);
                return;
            }
            p = ((BlockHitResult) hit).getBlockPos();
        }
        if (which == 1) pos1 = p.immutable(); else pos2 = p.immutable();
        SevenStarsBuilder.msg("Зона " + which + ": " + p.getX() + " " + p.getY() + " " + p.getZ(), true);
    }

    private static void info() {
        Box box = box();
        if (box == null) return;
        SevenStarsBuilder.msg("Зона: блоков " + box.volume() + ", команд /fill " + box.commands()
                + (pos1 == null || pos2 == null ? ". Точки: /sbr pos1, /sbr pos2" : ""), true);
    }

    private static void cancel() {
        boolean was = !QUEUE.isEmpty();
        QUEUE.clear();
        total = sent = 0;
        if (was) SevenStarsBuilder.msg("Замена остановлена.", true);
        else SevenStarsBuilder.msg("Очередь замены пуста.", false);
    }

    private static void replace(String fromRaw, String toRaw) {
        if (busy()) {
            SevenStarsBuilder.msg("Замена уже идёт: /sbr cancel — остановить", true);
            return;
        }
        if (SevenStarsBuilder.buildBusy()) {
            SevenStarsBuilder.msg("Сначала дождись окончания постройки (Enter / Backspace)", true);
            return;
        }
        String from, to;
        try {
            from = block(fromRaw);
            to = block(toRaw);
        } catch (IllegalArgumentException ex) {
            SevenStarsBuilder.msg("Ошибка: " + ex.getMessage(), true);
            return;
        }
        if (from.equals(to)) {
            SevenStarsBuilder.msg("Блоки совпадают — менять нечего", true);
            return;
        }
        Box box = box();
        if (box == null) return;
        long volume = box.volume();
        if (volume > MAX_ZONE) {
            SevenStarsBuilder.msg("Зона " + volume + " блоков — больше предела " + MAX_ZONE, true);
            return;
        }
        int cx = box.stepX(), cy = box.stepY(), cz = box.stepZ();
        int y2 = box.maxY();
        for (int y = box.minY(); y <= y2; y += cy) {
            int yy = Math.min(y + cy - 1, y2);
            for (int x = box.minX(); x <= box.maxX(); x += cx) {
                int xx = Math.min(x + cx - 1, box.maxX());
                for (int z = box.minZ(); z <= box.maxZ(); z += cz) {
                    int zz = Math.min(z + cz - 1, box.maxZ());
                    QUEUE.add("fill " + x + " " + y + " " + z + " " + xx + " " + yy + " " + zz
                            + " " + to + " replace " + from);
                }
            }
        }
        total = QUEUE.size();
        sent = 0;
        SevenStarsBuilder.msg("Замена " + from + " на " + to + ": команд " + total + ", блоков "
                + volume + ". /sbr cancel — остановить", true);
        if (from.equals("minecraft:air"))
            SevenStarsBuilder.msg("Внимание: фильтр air заполнит всю пустоту зоны.", true);
    }

    /** Выполнить одну команду из очереди замены за тик. */
    static void tick() {
        if (QUEUE.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            QUEUE.clear();
            total = sent = 0;
            return;
        }
        mc.player.commandUnsigned(QUEUE.removeFirst());
        sent++;
        if (QUEUE.isEmpty()) {
            SevenStarsBuilder.msg("Замена завершена: отправлено " + sent + " команд", true);
            total = sent = 0;
        } else if (sent % 20 == 0) {
            SevenStarsBuilder.msg("Замена: " + sent + " / " + total, false);
        }
    }

    private static String block(String raw) {
        String b = raw.trim().toLowerCase(Locale.ROOT);
        if (b.isEmpty()) throw new IllegalArgumentException("пустой блок");
        if (!b.contains(":")) b = "minecraft:" + b;
        if (!BLOCK.matcher(b).matches()) throw new IllegalArgumentException("некорректный блок '" + raw + "'");
        return b;
    }

    private record Box(int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                       int stepX, int stepY, int stepZ) {
        long volume() {
            return (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
        }

        int commands() {
            return ceil(maxX - minX + 1, stepX) * ceil(maxY - minY + 1, stepY)
                    * ceil(maxZ - minZ + 1, stepZ);
        }

        private static int ceil(int a, int b) { return (a + b - 1) / b; }
    }

    private static Box box() {
        if (pos1 == null || pos2 == null) {
            SevenStarsBuilder.msg("Задай две точки: /sbr pos1 и /sbr pos2", true);
            return null;
        }
        Level level = Minecraft.getInstance().level;
        if (level == null) return null;
        int minX = Math.min(pos1.getX(), pos2.getX());
        int maxX = Math.max(pos1.getX(), pos2.getX());
        int minZ = Math.min(pos1.getZ(), pos2.getZ());
        int maxZ = Math.max(pos1.getZ(), pos2.getZ());
        int minY = Math.max(Math.min(pos1.getY(), pos2.getY()), level.getMinBuildHeight());
        int maxY = Math.min(Math.max(pos1.getY(), pos2.getY()), level.getMaxBuildHeight() - 1);
        if (maxY < minY) {
            SevenStarsBuilder.msg("Зона вне высоты мира", true);
            return null;
        }
        int dx = maxX - minX + 1;
        int dy = maxY - minY + 1;
        int dz = maxZ - minZ + 1;
        int cz = Math.min(dz, MAX_FILL);
        int cy = Math.min(dy, MAX_FILL / cz);
        int cx = Math.min(dx, MAX_FILL / (cz * cy));
        return new Box(minX, minY, minZ, maxX, maxY, maxZ, cx, cy, cz);
    }
}
