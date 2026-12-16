package kitsort;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import org.lwjgl.glfw.GLFW;

import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;

public class KitSort implements ClientModInitializer {
    private static final int DELAY = 4; // тиков между перекладываниями (20 тиков = 1 сек)

    private final Properties chests = new Properties();
    private final Path file = FabricLoader.getInstance().getConfigDir().resolve("kitsort.properties");
    private final Set<Integer> tried = new HashSet<>();
    boolean enabled, bot; // оба режима по умолчанию выключены
    int toggleCode, botCode, markCode;
    private boolean openHeld, toggleHeld, botHeld, markHeld;
    private BlockPos usedChest;
    private long usedAt, ticks;
    private int menuId = -1, cooldown;
    private String category;
    private final Set<BlockPos> skip = new HashSet<>();
    private BlockPos target;
    private boolean walking, running, autoMenu;
    private int targetTicks, wait;

    @Override
    public void onInitializeClient() {
        load();
        toggleCode = Integer.parseInt(chests.getProperty("bind.toggle", "0"));
        botCode = Integer.parseInt(chests.getProperty("bind.bot", "0"));
        markCode = Integer.parseInt(chests.getProperty("bind.mark", "0"));
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private static boolean down(Minecraft mc, int code) {
        return code > 0 && InputConstants.isKeyDown(mc.getWindow(), code);
    }

    // включён только один режим: вручную или бот
    void setSort(boolean on) {
        enabled = on;
        if (on) bot = false;
    }

    void setBot(boolean on) {
        bot = on;
        if (on) enabled = false;
    }

    void bind(int which, int code) {
        if (which == 0) toggleCode = code;
        else if (which == 1) botCode = code;
        else markCode = code;
        chests.setProperty(new String[]{"bind.toggle", "bind.bot", "bind.mark"}[which], "" + code);
        save();
        // чтобы только что назначенная клавиша не сработала сразу
        toggleHeld = botHeld = markHeld = true;
    }

    private void tick(Minecraft mc) {
        ticks++;
        if (mc.player == null || mc.level == null || mc.gameMode == null) {
            return;
        }

        BlockPos looking = lookedChest(mc);
        boolean free = mc.screen == null; // не реагировать, пока открыт чат или меню

        boolean open = down(mc, GLFW.GLFW_KEY_B) && down(mc, GLFW.GLFW_KEY_U);
        if (free && open && !openHeld) mc.setScreen(new Panel(this));
        openHeld = open;

        boolean toggle = down(mc, toggleCode);
        if (free && toggle && !toggleHeld) {
            setSort(!enabled);
            say(mc, enabled ? "Сортировка включена" : "Сортировка выключена");
        }
        toggleHeld = toggle;

        boolean botKey = down(mc, botCode);
        if (free && botKey && !botHeld) {
            setBot(!bot);
            say(mc, bot ? "Авто включено" : "Авто выключено");
        }
        botHeld = botKey;

        boolean mark = down(mc, markCode);
        if (free && mark && !markHeld) {
            if (looking != null) mark(mc, looking);
            else say(mc, "Наведись на сундук");
        }
        markHeld = mark;

        if (!bot || mc.screen != null) stopWalking(mc);
        if (!bot) running = false;

        if (mc.screen == null) {
            menuId = -1;
            if (looking != null && mc.options.keyUse.isDown()) {
                usedChest = looking;
                usedAt = ticks;
            }
            if (bot) auto(mc);
            return;
        }

        if (!(mc.screen instanceof ContainerScreen) || !(mc.player.containerMenu instanceof ChestMenu menu)) return;

        if (menu.containerId != menuId) {
            menuId = menu.containerId;
            tried.clear();
            cooldown = DELAY * 2;
            // только сундук, по которому ты кликнул, а не меню сервера
            category = usedChest != null && ticks - usedAt < 40 ? chests.getProperty(id(mc, usedChest)) : null;
            autoMenu = running && target != null && target.equals(usedChest);
            if (autoMenu) {
                skip(mc, target);
                target = null;
            }
            usedChest = null;
        }

        if (!(enabled || bot) || category == null || --cooldown > 0 || !menu.getCarried().isEmpty()) return;

        int size = menu.slots.size();
        for (int i = size - 36; i < size; i++) {
            ItemStack stack = menu.slots.get(i).getItem();
            if (!stack.isEmpty() && category.equals(categoryOf(stack)) && tried.add(i)) {
                mc.gameMode.handleInventoryMouseClick(menu.containerId, i, 0, ClickType.QUICK_MOVE, mc.player);
                cooldown = DELAY;
                return;
            }
        }
        if (autoMenu) { // всё переложено: закрываем и идём дальше
            autoMenu = false;
            wait = 10;
            mc.player.closeContainer();
        }
    }

    private void auto(Minecraft mc) {
        if (!running) {
            running = true;
            skip.clear();
            target = null;
        }
        // аварийная остановка: нажми S
        if (mc.options.keyDown.isDown()) {
            bot = false;
            stopWalking(mc);
            say(mc, "Остановлено");
            return;
        }
        if (wait > 0) {
            wait--;
            return;
        }
        if (target == null) {
            target = nextChest(mc);
            targetTicks = 0;
            if (target == null) {
                bot = false;
                stopWalking(mc);
                say(mc, "Готово: больше нечего или некуда складывать");
                return;
            }
        }
        if (++targetTicks > 200) { // не смог дойти за 10 секунд
            say(mc, "Не могу дойти до сундука, пропускаю");
            skip(mc, target);
            target = null;
            stopWalking(mc);
            return;
        }

        Vec3 eye = mc.player.getEyePosition();
        Vec3 d = Vec3.atCenterOf(target).subtract(eye);
        mc.player.setYRot((float) Math.toDegrees(Math.atan2(d.z, d.x)) - 90);
        mc.player.setXRot((float) -Math.toDegrees(Math.atan2(d.y, Math.hypot(d.x, d.z))));

        if (d.length() > 3.8) {
            walking = true;
            mc.options.keyUp.setDown(true);
            mc.options.keyJump.setDown(mc.player.horizontalCollision);
            return;
        }
        stopWalking(mc);
        BlockPos seen = lookedChest(mc);
        if (seen != null && mc.hitResult instanceof BlockHitResult hit
                && chests.getProperty(id(mc, seen), "").equals(chests.getProperty(id(mc, target), "?"))) {
            target = seen;
            usedChest = seen;
            usedAt = ticks;
            mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, hit);
            wait = 30; // ждём, пока сервер откроет сундук
        }
    }

    private BlockPos nextChest(Minecraft mc) {
        Set<String> have = new HashSet<>();
        for (int i = 0; i < 36; i++) {
            ItemStack stack = mc.player.getInventory().getItem(i);
            String cat = stack.isEmpty() ? null : categoryOf(stack);
            if (cat != null) have.add(cat);
        }
        String prefix = id(mc, BlockPos.ZERO);
        prefix = prefix.substring(0, prefix.lastIndexOf('|') + 1);
        BlockPos best = null;
        double bestDist = 32 * 32; // только сундуки ближе 32 блоков
        for (String k : chests.stringPropertyNames()) {
            if (!k.startsWith(prefix) || !have.contains(chests.getProperty(k))) continue;
            BlockPos pos = BlockPos.of(Long.parseLong(k.substring(prefix.length())));
            double dist = mc.player.getEyePosition().distanceToSqr(Vec3.atCenterOf(pos));
            if (dist < bestDist && !skip.contains(pos)
                    && mc.level.getBlockState(pos).getBlock() instanceof ChestBlock) {
                best = pos;
                bestDist = dist;
            }
        }
        return best;
    }

    private void skip(Minecraft mc, BlockPos pos) {
        skip.add(pos);
        BlockState state = mc.level.getBlockState(pos);
        if (state.getBlock() instanceof ChestBlock && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
            skip.add(pos.relative(ChestBlock.getConnectedDirection(state)));
        }
    }

    private void stopWalking(Minecraft mc) {
        if (!walking) return;
        walking = false;
        mc.options.keyUp.setDown(false);
        mc.options.keyJump.setDown(false);
    }

    private BlockPos lookedChest(Minecraft mc) {
        if (mc.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
                && mc.level.getBlockState(hit.getBlockPos()).getBlock() instanceof ChestBlock) {
            return hit.getBlockPos();
        }
        return null;
    }

    private void mark(Minecraft mc, BlockPos pos) {
        ItemStack held = mc.player.getMainHandItem();
        String cat = held.isEmpty() ? null : categoryOf(held);
        if (!held.isEmpty() && cat == null) {
            say(mc, "Для этого предмета нет категории");
            return;
        }
        set(mc, pos, cat);
        BlockState state = mc.level.getBlockState(pos);
        if (state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
            set(mc, pos.relative(ChestBlock.getConnectedDirection(state)), cat);
        }
        save();
        say(mc, cat == null ? "Отметка снята" : "Сундук: " + cat);
    }

    private void set(Minecraft mc, BlockPos pos, String cat) {
        if (cat == null) chests.remove(id(mc, pos));
        else chests.setProperty(id(mc, pos), cat);
    }

    private String id(Minecraft mc, BlockPos pos) {
        String server = mc.getCurrentServer() == null ? "local" : mc.getCurrentServer().ip;
        return server + "|" + mc.level.dimension() + "|" + pos.asLong();
    }

    private static String categoryOf(ItemStack stack) {
        String n = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
        if (n.equals("totem_of_undying")) return "тотемы";
        if (n.endsWith("_log") || n.endsWith("_wood") || n.endsWith("_planks")) return "дерево";
        if (n.endsWith("_ore")) return "руды";
        if (n.equals("experience_bottle")) return "опыт";
        if (n.endsWith("_helmet")) return "шлемы";
        if (n.endsWith("_chestplate")) return "нагрудники";
        if (n.endsWith("_leggings")) return "штаны";
        if (n.endsWith("_boots")) return "ботинки";
        if (n.equals("shield")) return "щиты";
        if (n.endsWith("_sword")) return "мечи";
        if (n.equals("bow")) return "луки";
        if (n.endsWith("arrow")) return "стрелы";
        if (n.endsWith("_pickaxe")) return "кирки";
        if (n.endsWith("_axe")) return "топоры";
        if (n.endsWith("_shovel")) return "лопаты";
        if (n.endsWith("_hoe")) return "мотыги";
        if (n.equals("fishing_rod")) return "удочки";
        if (n.endsWith("golden_apple")) return "яблоки";
        if (n.startsWith("cooked_")) return "еда";
        return null;
    }

    private void say(Minecraft mc, String text) {
        mc.player.displayClientMessage(Component.literal("[modforcliend] " + text), true);
    }

    private void load() {
        if (!Files.exists(file)) return;
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            chests.load(r);
        } catch (Exception e) {
            System.err.println("[modforcliend] " + e);
        }
    }

    private void save() {
        try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            chests.store(w, "KitSort");
        } catch (Exception e) {
            System.err.println("[modforcliend] " + e);
        }
    }
}
