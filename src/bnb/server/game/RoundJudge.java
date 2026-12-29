package bnb.server.game;

import bnb.common.GameConfig;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 死亡、击杀归属、胜负判定与结算统计（S-11，设计说明 §2.6 / §5.1 / §7.7）。
 *
 * <p>纯逻辑类，不依赖网络与线程；由 {@link GameRoom} 在调度线程内调用，也可直接单测。
 *
 * <p>规则摘要：
 * <ul>
 *   <li>死亡判定：存活玩家按其"所在格"（{@link PlayerEntity#cellOf(int[])}）查询活跃水柱格映射，
 *       命中即淘汰；先收集全部死亡再统一应用（同 tick 互不影响）；</li>
 *   <li>击杀归属：取该格水柱来源水泡主人（{@code BlastCell.ownerId}，同格取 {@code seq} 最小来源）；
 *       主人为 0 或不存在为无主，{@code killerId=0} 且不加击杀；主人为死者本人为自杀，
 *       {@code killerId=0} 且不加击杀；击杀者同 tick 死亡仍正常加击杀；</li>
 *   <li>存活时长：死亡时记为当时 PLAYING 已进行毫秒；回合结束时仍存活者记为当前已进行毫秒；
 *       中途离开者由 {@link GameRoom} 在其离开时记录；</li>
 *   <li>胜负判定（仅在发生死亡、到达限时或处理了离开事件时由 {@code GameRoom} 调用）：
 *       离开后非离开玩家只剩 1 人 → {@code OPPONENTS_LEFT}（存活则胜者为该玩家，否则 0）；
 *       存活 1 人 → {@code LAST_SURVIVOR}；存活 0 人 → {@code ALL_DEAD}；
 *       存活 ≥ 2 且 PLAYING 已进行 ≥ {@link GameConfig#ROUND_TIME_LIMIT_MS} → {@code TIMEOUT}；
 *       全部玩家已离开 → 不产生结算（{@link Optional#empty()}）。</li>
 * </ul>
 */
public final class RoundJudge {

    /**
     * 单次死亡结算事件（供 {@link GameRoom} 发送 {@code DEAD|playerId|killerId}）。
     *
     * @param playerId 阵亡玩家编号
     * @param killerId 击杀归属玩家编号；自杀或无主为 0
     */
    public record DeathEvent(int playerId, int killerId) {
    }

    /**
     * 判定并应用本 tick 死亡：收集所有被水柱命中的存活玩家，统一更新存活状态、击杀数与存活时长。
     *
     * @param players          全部开局玩家（含已死亡、已离开者）
     * @param blasts           当前活跃水柱格映射（{@code idx = y * MAP_COLS + x -> BlastCell}；可为 null/空）
     * @param playingElapsedMs PLAYING 阶段已进行毫秒（由 tick 推导，不使用墙钟）
     * @return 本 tick 死亡事件列表，按 {@code playerId} 升序
     */
    public List<DeathEvent> evaluateDeaths(List<PlayerEntity> players, Map<Integer, BlastCell> blasts,
                                           int playingElapsedMs) {
        Objects.requireNonNull(players, "players");
        if (blasts == null || blasts.isEmpty()) {
            return List.of();
        }
        List<DeathEvent> deaths = new ArrayList<>();
        int[] cell = new int[2];
        for (PlayerEntity player : players) {
            if (player == null || !player.isAlive()) {
                continue;
            }
            player.cellOf(cell);
            int idx = cell[1] * GameConfig.MAP_COLS + cell[0];
            BlastCell blast = blasts.get(idx);
            if (blast == null) {
                continue;
            }
            int ownerId = blast.ownerId();
            int killerId = 0;
            if (ownerId != 0 && ownerId != player.getId() && findPlayer(players, ownerId) != null) {
                killerId = ownerId;
            }
            deaths.add(new DeathEvent(player.getId(), killerId));
        }
        deaths.sort(Comparator.comparingInt(DeathEvent::playerId));

        // 先统一标记全部死亡（互不影响），再按归属增加击杀（击杀者同 tick 死亡仍正常计）
        for (DeathEvent death : deaths) {
            PlayerEntity victim = findPlayer(players, death.playerId());
            if (victim != null) {
                victim.markDead();
                victim.setSurvivedMs(playingElapsedMs);
            }
        }
        for (DeathEvent death : deaths) {
            if (death.killerId() == 0) {
                continue;
            }
            PlayerEntity killer = findPlayer(players, death.killerId());
            if (killer != null) {
                killer.addKill();
            }
        }
        return List.copyOf(deaths);
    }

    /**
     * 胜负判定：仅在发生死亡、到达限时或处理了离开事件时调用。
     *
     * @param players          全部开局玩家（含已死亡、已离开者）
     * @param playingElapsedMs PLAYING 阶段已进行毫秒
     * @param leftPlayerIds    已离开/断线的玩家编号集合（累计；可为 null/空）
     * @return 回合结算结果；未达结束条件或全部玩家均已离开时返回 {@link Optional#empty()}
     */
    public Optional<RoundResult> checkEnd(List<PlayerEntity> players, int playingElapsedMs,
                                          Set<Integer> leftPlayerIds) {
        Objects.requireNonNull(players, "players");
        Set<Integer> lefts = leftPlayerIds == null ? Set.of() : leftPlayerIds;

        boolean anyLeft = false;
        int nonLeftCount = 0;
        PlayerEntity soleNonLeft = null;
        int aliveCount = 0;
        PlayerEntity lastAlive = null;
        for (PlayerEntity player : players) {
            if (player == null) {
                continue;
            }
            boolean left = lefts.contains(player.getId());
            if (left) {
                anyLeft = true;
            } else {
                nonLeftCount++;
                soleNonLeft = player;
                if (player.isAlive()) {
                    aliveCount++;
                    lastAlive = player;
                }
            }
        }

        // 全部对局玩家均已离开：不产生 GAME_OVER（房间销毁由 S-12 处理）
        if (anyLeft && nonLeftCount == 0) {
            return Optional.empty();
        }

        String reason;
        int winnerId;
        if (anyLeft && nonLeftCount == 1) {
            reason = RoundResult.OPPONENTS_LEFT;
            winnerId = soleNonLeft != null && soleNonLeft.isAlive() ? soleNonLeft.getId() : 0;
        } else if (aliveCount == 1) {
            reason = RoundResult.LAST_SURVIVOR;
            winnerId = lastAlive.getId();
        } else if (aliveCount == 0) {
            reason = RoundResult.ALL_DEAD;
            winnerId = 0;
        } else if (playingElapsedMs >= GameConfig.ROUND_TIME_LIMIT_MS) {
            reason = RoundResult.TIMEOUT;
            winnerId = 0;
        } else {
            return Optional.empty();
        }

        // 回合结束时仍存活者记为当前 PLAYING 已进行毫秒
        for (PlayerEntity player : players) {
            if (player != null && player.isAlive() && !lefts.contains(player.getId())) {
                player.setSurvivedMs(playingElapsedMs);
            }
        }
        return Optional.of(new RoundResult(reason, winnerId, encodeStats(players)));
    }

    /**
     * 编码结算 {@code stats} 字段：全部开局玩家（含已死亡/中途离开者）按 {@code playerId} 升序，
     * 每项 {@code id,kills,survivedMs,alive}，项间以 {@code ';'} 分隔。
     *
     * @param players 全部开局玩家
     * @return {@code stats} 字符串
     */
    public String encodeStats(List<PlayerEntity> players) {
        Objects.requireNonNull(players, "players");
        List<PlayerEntity> sorted = new ArrayList<>(players);
        sorted.sort(Comparator.comparingInt(PlayerEntity::getId));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < sorted.size(); i++) {
            PlayerEntity p = sorted.get(i);
            if (i > 0) {
                sb.append(';');
            }
            sb.append(p.getId()).append(',')
                    .append(p.getKills()).append(',')
                    .append(p.getSurvivedMs()).append(',')
                    .append(p.isAlive() ? 1 : 0);
        }
        return sb.toString();
    }

    private static PlayerEntity findPlayer(List<PlayerEntity> players, int playerId) {
        for (PlayerEntity player : players) {
            if (player != null && player.getId() == playerId) {
                return player;
            }
        }
        return null;
    }
}
