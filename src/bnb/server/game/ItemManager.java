package bnb.server.game;

import bnb.common.GameConfig;
import bnb.common.ItemType;

import java.util.Collections;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.TreeMap;

/**
 * 道具管理器（S-10）：软箱摧毁掉落判定、地上道具表、水柱销毁与玩家落位拾取。
 *
 * <p>规则（设计说明 §2.5 / §5.1，S-10 任务卡）：
 * <ul>
 *   <li>对每个被摧毁软箱独立判定：先 {@code rng.nextInt(100) < 30} 决定是否掉落，
 *       掉落后再 {@code rng.nextInt(100)} 选类型（0–39 POWER、40–79 BOMB、80–99 SPEED）；
 *       随机源由外部注入，禁止使用 {@code Math.random()}；</li>
 *   <li>地上表按格索引 {@code (x, y)}，每格至多 1 个道具；道具不阻挡移动；</li>
 *   <li>每次 {@link #onBoxDestroyed(int, int, int)} 记录当前爆炸批次为道具的保护批次；
 *       当轮水柱（含同一 tick 的连锁水柱，同属一批次）不销毁该道具；水柱消失后道具仍留在地上可拾取；
 *       只有批次更新的水柱（之后新的爆炸在该格产生水柱）才销毁它；早就在地上的道具被新水柱覆盖即销毁；</li>
 *   <li>拾取仅在存活玩家落位时由调用方触发；道具被移除并应用属性（上限 5，已达上限仍消耗但属性不变）。</li>
 * </ul>
 *
 * <p>本类不是线程安全的，应由对局线程串行访问。
 */
public final class ItemManager {

    /** 掉落概率阈值（百分比，来自 {@link GameConfig#ITEM_DROP_RATE} = 0.30 → 30）。 */
    private static final int DROP_THRESHOLD = (int) Math.round(GameConfig.ITEM_DROP_RATE * 100);

    /** 威力道具权重上限（0 ~ POWER-1）。 */
    private static final int POWER_UPPER = GameConfig.ITEM_WEIGHT_POWER;

    /** 炸弹数道具权重上限（POWER ~ POWER+BOMB-1）。 */
    private static final int BOMB_UPPER = GameConfig.ITEM_WEIGHT_POWER + GameConfig.ITEM_WEIGHT_BOMB;

    /** 地上道具（格坐标 + 类型 + 掉落时的保护爆炸批次）。 */
    private static final class GroundItem {
        final int x;
        final int y;
        final ItemType type;
        final int protectionBatch;

        GroundItem(int x, int y, ItemType type, int protectionBatch) {
            this.x = x;
            this.y = y;
            this.type = type;
            this.protectionBatch = protectionBatch;
        }
    }

    /** 外部注入的随机源（固定种子可复现）。 */
    private final Random rng;

    /** 地上道具表：key = y * MAP_COLS + x（按 (y, x) 升序存储）。 */
    private final Map<Integer, GroundItem> items = new TreeMap<>();

    /** 拾取事件回调（默认空实现）。 */
    private PickupListener pickupListener = PickupListener.NONE;

    /**
     * 创建道具管理器。
     *
     * @param rng 随机源（不能为 null；固定种子可复现掉落序列）
     */
    public ItemManager(Random rng) {
        this.rng = Objects.requireNonNull(rng, "rng");
    }

    /**
     * 设置拾取事件回调（测试/日志使用；null 视为空实现）。
     *
     * @param listener 回调
     */
    public void setPickupListener(PickupListener listener) {
        this.pickupListener = listener == null ? PickupListener.NONE : listener;
    }

    /**
     * 软箱在 {@code (x, y)} 被摧毁：独立判定是否掉落道具，并在掉落时记录保护批次 {@code blastBatch}。
     *
     * <p>随机顺序固定：先 {@code nextInt(100)} 判掉落，掉落后再 {@code nextInt(100)} 选类型。
     * 每格至多 1 个道具：若该格已有道具，本次判定仍消耗随机数但不覆盖已有道具。
     *
     * @param x         被摧毁软箱格列坐标
     * @param y         被摧毁软箱格行坐标
     * @param blastBatch 产生本次摧毁的爆炸批次（当轮水柱同批次，道具对其免疫）
     */
    public void onBoxDestroyed(int x, int y, int blastBatch) {
        int dropRoll = rng.nextInt(100);
        if (dropRoll >= DROP_THRESHOLD) {
            return;
        }
        int typeRoll = rng.nextInt(100);
        ItemType type;
        if (typeRoll < POWER_UPPER) {
            type = ItemType.POWER;
        } else if (typeRoll < BOMB_UPPER) {
            type = ItemType.BOMB;
        } else {
            type = ItemType.SPEED;
        }
        int key = cellKey(x, y);
        if (items.containsKey(key)) {
            return;
        }
        items.put(key, new GroundItem(x, y, type, blastBatch));
    }

    /**
     * 用当前活跃水柱清理旧道具。
     *
     * <p>仅当某格活跃水柱的最新覆盖批次 {@code blast.batch()} 严格晚于道具的保护批次时才销毁该道具；
     * 与道具掉落同批次（当轮水柱，含同 tick 连锁）的水柱不会销毁它。每个 PLAYING tick 调用一次。
     *
     * @param activeBlasts 当前活跃水柱映射（{@code idx -> BlastCell}；可为 null/空）
     */
    public void expireUnderBlasts(Map<Integer, BlastCell> activeBlasts) {
        if (activeBlasts == null || activeBlasts.isEmpty() || items.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<Integer, GroundItem>> it = items.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, GroundItem> entry = it.next();
            BlastCell blast = activeBlasts.get(entry.getKey());
            if (blast != null && blast.batch() > entry.getValue().protectionBatch) {
                it.remove();
            }
        }
    }

    /**
     * 玩家拾取指定格的道具：仅存活玩家可拾取；移除道具并应用属性；触发拾取事件。
     *
     * <p>调用方负责仅在玩家落位时调用（S-10 由 {@code GameRoom} ⑤ 阶段对落位事件调用）；
     * 本方法过滤已死亡/不存在的玩家。属性已达上限（5）时道具仍被消耗，属性不变。
     *
     * @param x      格列坐标
     * @param y      格行坐标
     * @param player 拾取玩家
     * @return 拾取到的道具类型；该格无道具或玩家不存活时返回 {@link Optional#empty()}
     */
    public Optional<ItemType> pickupAt(int x, int y, PlayerEntity player) {
        if (player == null || !player.isAlive()) {
            return Optional.empty();
        }
        GroundItem item = items.remove(cellKey(x, y));
        if (item == null) {
            return Optional.empty();
        }
        applyEffect(item.type, player);
        pickupListener.onPickup(player.getId(), item.type);
        return Optional.of(item.type);
    }

    /** 应用道具效果（不超过上限；已达上限时保持不变）。 */
    private static void applyEffect(ItemType type, PlayerEntity player) {
        switch (type) {
            case POWER -> {
                if (player.getPower() < GameConfig.MAX_EXPLOSION_RANGE) {
                    player.setPower(player.getPower() + 1);
                }
            }
            case BOMB -> {
                if (player.getMaxBombs() < GameConfig.MAX_BOMB_LIMIT) {
                    player.setMaxBombs(player.getMaxBombs() + 1);
                }
            }
            case SPEED -> {
                if (player.getSpeed() < GameConfig.MAX_SPEED) {
                    player.setSpeed(player.getSpeed() + 1);
                }
            }
            default -> {
                // 枚举已穷尽
            }
        }
    }

    /**
     * 查询指定格的地上道具。
     *
     * @param x 格列坐标
     * @param y 格行坐标
     * @return 道具类型；无则返回空
     */
    public Optional<ItemType> itemAt(int x, int y) {
        GroundItem item = items.get(cellKey(x, y));
        return item == null ? Optional.empty() : Optional.of(item.type);
    }

    /**
     * 返回当前地上道具映射（按 {@code (y, x)} 升序的不可变快照）：{@code idx -> ItemType}。
     *
     * @return 地上道具映射
     */
    public Map<Integer, ItemType> items() {
        Map<Integer, ItemType> result = new TreeMap<>();
        for (Map.Entry<Integer, GroundItem> entry : items.entrySet()) {
            result.put(entry.getKey(), entry.getValue().type);
        }
        return Collections.unmodifiableMap(result);
    }

    /** 返回当前地上道具数量。 */
    public int count() {
        return items.size();
    }

    /** 格坐标编码为地上表键（{@code y * MAP_COLS + x}，自然序即 (y, x) 升序）。 */
    private static int cellKey(int x, int y) {
        return y * GameConfig.MAP_COLS + x;
    }
}
