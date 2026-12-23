package bnb.server.game;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 一次爆炸结算结果（S-09，接口约定 §7.7；S-10 增补爆炸批次）。
 *
 * <p>包含本 tick 被摧毁的软箱格列表（供 S-10 道具掉落判定使用）、当前全部活跃水柱格映射，
 * 以及本 tick 的爆炸批次 {@code blastBatch}（本 tick 新掉落道具的保护批次）。
 */
public final class ExplosionResult {

    /** 当前全部活跃水柱：{@code idx -> BlastCell}，按 idx 升序不可变映射。 */
    private final Map<Integer, BlastCell> activeBlasts;

    /** 本 tick 被摧毁的软箱格列表（每项 {@code [x, y]}）。 */
    private final List<int[]> destroyedBoxes;

    /** 本 tick（本次 process 调用）的爆炸批次。 */
    private final int blastBatch;

    ExplosionResult(Map<Integer, BlastCell> activeBlasts, List<int[]> destroyedBoxes, int blastBatch) {
        this.activeBlasts = Collections.unmodifiableMap(new TreeMap<>(activeBlasts));
        List<int[]> copy = new ArrayList<>(destroyedBoxes.size());
        for (int[] cell : destroyedBoxes) {
            copy.add(new int[]{cell[0], cell[1]});
        }
        this.destroyedBoxes = Collections.unmodifiableList(copy);
        this.blastBatch = blastBatch;
    }

    /**
     * 返回当前全部活跃水柱格（按 idx 升序的不可变映射）。
     *
     * @return {@code idx -> BlastCell}
     */
    public Map<Integer, BlastCell> getActiveBlasts() {
        return activeBlasts;
    }

    /**
     * 返回本 tick 被摧毁的软箱格列表（每项 {@code [x, y]}，按摧毁顺序）。
     *
     * @return 被摧毁软箱格列表
     */
    public List<int[]> getDestroyedBoxes() {
        return destroyedBoxes;
    }

    /**
     * 返回本 tick 的爆炸批次（同一 tick 连锁的水柱同属该批次；本 tick 箱毁掉落的道具以它为保护批次）。
     *
     * @return 本 tick 爆炸批次
     */
    public int getBlastBatch() {
        return blastBatch;
    }
}
