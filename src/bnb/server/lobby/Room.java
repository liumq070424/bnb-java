package bnb.server.lobby;

import bnb.common.GameConfig;
import bnb.common.Message;
import bnb.common.MessageType;
import bnb.server.game.GameRoom;
import bnb.server.game.GameScheduler;
import bnb.server.game.Member;
import bnb.server.game.RoundListener;
import bnb.server.game.RoundResult;
import bnb.server.net.RequestException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 房间（S-04，接口约定 §5.1 / §5.2 / §5.3 / §6 / §7.5）。
 *
 * <p>负责成员列表（按加入顺序，即槽位 / 出生点顺序）、房主、准备状态、房间状态机、
 * 离开与房主转移、开局条件校验、聊天广播与房间报文组装。
 *
 * <p><b>锁约定</b>：成员、房主、准备状态与 {@link RoomState} 的读写都在 {@code synchronized(room)} 内完成；
 * 锁内只做状态变更与 {@link bnb.server.net.ClientConnection#send(Message)} 入队，不做阻塞 IO。
 * 全局锁顺序为 {@code LobbyManager → Room}；房间变空后由 {@link #leave} 在释放 Room 锁之后回调
 * {@link LobbyManager#onRoomEmpty(Room)} 从房间表移除（该回调内部按 LobbyManager → Room 顺序加锁）。
 *
 * <p>若房间已因全员离开而销毁，后续 {@link #join} 抛出 411。
 */
public final class Room {

    /**
     * {@link #join(Session)} 的成功结果。
     *
     * @param roomId 房间号
     * @param slot   分配的槽位下标（从 0 开始，等于加入顺序下标）
     */
    public record JoinResult(int roomId, int slot) {
    }

    /**
     * 对局启动观察钩子（S-04 过渡接口，保留给测试与外部观察）。
     *
     * <p>{@link #requestStart(Session)} 校验通过后始终创建 {@link GameRoom} 并注册到共享
     * {@link GameScheduler}（正式启动入口）；随后在 Room 锁外额外回调本接口（若已注册）。
     * 本钩子不是唯一启动入口，不注册也不影响对局正常启动。
     */
    @FunctionalInterface
    public interface GameStartListener {
        /**
         * 房间已开始对局（状态已置为 PLAYING，GAME_START 已入队，GameRoom 已创建并注册）。
         *
         * @param room 已进入 PLAYING 的房间
         */
        void onGameStart(Room room);
    }

    /** 所属大厅管理器（用于房间变空时从房间表移除）。 */
    private final LobbyManager lobbyManager;

    /** 房间号（全局自增、不复用）。 */
    private final int roomId;

    /** 房间名（已 trim）。 */
    private final String roomName;

    /** 成员列表（按加入顺序；ArrayList 保序）。 */
    private final List<Session> members = new ArrayList<>();

    /** 已准备的非房主成员集合。 */
    private final Set<Session> readyMembers = new HashSet<>();

    /** 结算阶段已确认返回房间的成员集合（S-12 完整流程使用）。 */
    private final Set<Session> returned = new HashSet<>();

    /** 结算返回超时任务句柄（S-12；仅 RESULT 阶段存在，由共享 GameScheduler 驱动）。 */
    private GameScheduler.TimeoutHandle returnTimeout;

    /** 当前房主；房间为空时为 null。 */
    private Session host;

    /** 当前房间状态（初始 WAITING）。 */
    private RoomState state = RoomState.WAITING;

    /** 是否已销毁（全员离开后置位；之后不再允许加入）。 */
    private boolean destroyed = false;

    /** 对局启动钩子（S-04 过渡接口；默认 null 表示空操作；不影响 GameRoom 正式启动）。 */
    private GameStartListener gameStartListener;

    /** 当前对局实例（S-06；WAITING 阶段为 null，取消/重置后清空）。 */
    private volatile GameRoom gameRoom;

    /** 对局代次：每次开局/取消/重置递增，用于过滤旧 GameRoom 的迟到广播。 */
    private long gameGeneration = 0;

    /**
     * 创建房间（由 {@link LobbyManager#createRoom(Session, String)} 调用，初始无成员）。
     *
     * @param lobbyManager 所属大厅管理器
     * @param roomId       房间号
     * @param roomName     已校验并 trim 的房间名
     */
    Room(LobbyManager lobbyManager, int roomId, String roomName) {
        this.lobbyManager = lobbyManager;
        this.roomId = roomId;
        this.roomName = roomName;
    }

    // ==================== 只读查询 ====================

    /** 返回房间号。 */
    public int getRoomId() {
        return roomId;
    }

    /** 返回房间名（已 trim）。 */
    public String getRoomName() {
        return roomName;
    }

    /** 返回当前房间状态。 */
    public synchronized RoomState getState() {
        return state;
    }

    /** 返回房主 {@code playerId}；房间为空时返回 0。 */
    public synchronized int getHostId() {
        return host == null ? 0 : host.getPlayerId();
    }

    /** 返回当前成员数量。 */
    public synchronized int getMemberCount() {
        return members.size();
    }

    /** 返回当前成员快照（按加入顺序）。 */
    public synchronized List<Session> getMembers() {
        return List.copyOf(members);
    }

    /** 房间当前是否没有成员。 */
    public synchronized boolean isEmpty() {
        return members.isEmpty();
    }

    /** 房间是否已销毁（全员离开后不再可用）。 */
    public synchronized boolean isDestroyed() {
        return destroyed;
    }

    /** 指定会话是否为当前成员。 */
    public synchronized boolean isMember(Session s) {
        return s != null && members.contains(s);
    }

    /** 指定会话是否为当前房主。 */
    public synchronized boolean isHost(Session s) {
        return s != null && host == s;
    }

    /** 指定成员当前是否已准备（房主恒为未准备）。 */
    public synchronized boolean isReady(Session s) {
        return s != null && readyMembers.contains(s);
    }

    /**
     * 返回 {@code ROOM_JOINED} / {@code ROOM_UPDATE} 使用的 {@code players} 字段：
     * {@code id:name:ready;...}，按加入顺序排列。
     *
     * @return 玩家列表字符串
     */
    public synchronized String encodePlayers() {
        return encodePlayersLocked();
    }

    /** 生成房间列表项快照（用于 {@code ROOM_LIST}）。 */
    public synchronized RoomInfo toInfo() {
        return new RoomInfo(roomId, roomName, members.size(), GameConfig.MAX_PLAYERS_PER_ROOM,
                state, host == null ? 0 : host.getPlayerId());
    }

    /** 返回当前对局实例（S-06 接入后非空；未开局或已取消/重置时为 null）。 */
    public GameRoom getGameRoom() {
        return gameRoom;
    }

    /** 注册对局启动钩子（S-06 接入；传 null 表示空操作）。 */
    public synchronized void setGameStartListener(GameStartListener listener) {
        this.gameStartListener = listener;
    }

    // ==================== 成员与状态操作 ====================

    /**
     * 加入房间（接口约定 §7.5）。
     *
     * <p>仅当房间未被销毁、会话不在任何其他房间、房间处于 {@link RoomState#WAITING}
     * 且人数小于 {@code MAX_PLAYERS_PER_ROOM} 时可加入。成功后按加入顺序分配槽位，
     * 向加入者发送 {@code ROOM_JOINED|roomId|roomName|hostId|players}，
     * 再向房间内所有成员（含新成员）广播 {@code ROOM_UPDATE|roomId|roomName|hostId|players}。
     *
     * @param s 要加入的已登录会话
     * @return 加入结果（房间号与槽位下标）
     * @throws RequestException 411 房间已销毁 / 410 已在房间 / 413 非 WAITING / 412 满员 / 401 未登录
     */
    public JoinResult join(Session s) {
        if (s == null) {
            throw new RequestException(RequestException.NOT_LOGGED_IN, "请先登录");
        }
        synchronized (this) {
            if (destroyed) {
                throw new RequestException(RequestException.ROOM_NOT_FOUND, "房间不存在或已解散");
            }
            if (s.getRoom() != null) {
                throw new RequestException(RequestException.ALREADY_IN_ROOM, "你已在房间中");
            }
            if (state != RoomState.WAITING) {
                throw new RequestException(RequestException.ROOM_PLAYING, "房间正在游戏中，暂时无法加入");
            }
            if (members.size() >= GameConfig.MAX_PLAYERS_PER_ROOM) {
                throw new RequestException(RequestException.ROOM_FULL, "房间已满（最多 4 人）");
            }
            members.add(s);
            readyMembers.remove(s);
            returned.remove(s);
            s.setRoom(this);
            if (host == null) {
                host = s;
            }
            int slot = members.size() - 1;
            s.getConnection().send(buildRoomMessageLocked(MessageType.ROOM_JOINED));
            broadcastRoomUpdateLocked();
            return new JoinResult(roomId, slot);
        }
    }

    /**
     * 离开房间（接口约定 §7.5 / S-12）。
     *
     * <p>各阶段处理（全部在 {@code synchronized(this)} 内完成）：
     * <ul>
     *   <li>{@link RoomState#PLAYING}：先向 {@link GameRoom#onPlayerLeft(int)} 投递离开事件，由 S-11
     *       在下一 tick 标记淘汰并按 {@code OPPONENTS_LEFT} 等规则结算；</li>
     *   <li>{@link RoomState#RESULT}：从成员与 {@code returned} 移除；剩余在线成员全部已返回则立即
     *       {@link #resetToWaiting()}，无人则销毁；否则广播 {@code ROOM_UPDATE}；</li>
     *   <li>{@link RoomState#WAITING}：移除成员、房主转移、广播 {@code ROOM_UPDATE}；</li>
     *   <li>离开者为房主时转移给剩余成员中最早加入者（准备状态清零）；</li>
     *   <li>{@code VOLUNTARY} 向离开者发送 {@code ROOM_LEFT|roomId}（断线跳过）；</li>
     *   <li>房间变空：取消调度与结算超时、标记销毁并从大厅房间表移除（不发 {@code GAME_OVER} / {@code ROOM_UPDATE}）。</li>
     * </ul>
     *
     * @param s      离开的会话
     * @param reason 离开原因
     * @throws RequestException 414 该会话不是本房间成员
     */
    public void leave(Session s, LeaveReason reason) {
        if (s == null) {
            throw new RequestException(RequestException.NOT_IN_ROOM, "你不在任何房间中");
        }
        LeaveReason effectiveReason = reason == null ? LeaveReason.DISCONNECTED : reason;
        boolean becameEmpty;
        GameRoom gameToCancel = null;
        synchronized (this) {
            int index = members.indexOf(s);
            if (index < 0) {
                if (s.getRoom() == this) {
                    s.setRoom(null);
                }
                throw new RequestException(RequestException.NOT_IN_ROOM, "你不在任何房间中");
            }
            members.remove(index);
            readyMembers.remove(s);
            returned.remove(s);
            s.setRoom(null);

            // S-11/S-12：PLAYING 阶段离开把成员投递给 GameRoom，下一 tick 标记淘汰并按 S-11 结算
            if (state == RoomState.PLAYING && gameRoom != null) {
                gameRoom.onPlayerLeft(s.getPlayerId());
            }

            if (host == s) {
                host = members.isEmpty() ? null : members.get(0);
                if (host != null) {
                    // 新房主不保留此前作为普通成员时的准备状态
                    readyMembers.remove(host);
                }
            }

            becameEmpty = members.isEmpty();
            if (becameEmpty) {
                destroyed = true;
                gameGeneration++;
                cancelReturnTimeoutLocked();
                gameToCancel = gameRoom;
                gameRoom = null;
            } else if (state == RoomState.RESULT) {
                // RESULT 阶段成员离开：仅当剩余在线成员全部已返回时立即重置（广播一次重置 ROOM_UPDATE）；
                // 未重置时不广播未重置的成员变化 ROOM_UPDATE（避免已发送 BACK_TO_ROOM 的客户端提前切回 ROOM）
                if (returned.containsAll(members)) {
                    resetToWaitingLocked();
                }
            } else {
                broadcastRoomUpdateLocked();
            }
            if (effectiveReason == LeaveReason.VOLUNTARY) {
                s.getConnection().send(new Message(MessageType.ROOM_LEFT, String.valueOf(roomId)));
            }
        }
        if (gameToCancel != null) {
            gameToCancel.cancel();
        }
        if (becameEmpty) {
            lobbyManager.onRoomEmpty(this);
        }
    }

    /**
     * 设置准备状态（接口约定 §7.5）。
     *
     * <p>仅 {@link RoomState#WAITING} 状态的非房主成员可设置；房主调用或非 WAITING 状态均抛出 417。
     * 设置后向房间内所有成员广播 {@code ROOM_UPDATE}。
     *
     * @param s     操作的成员
     * @param ready true 已准备 / false 取消准备
     * @throws RequestException 414 不是本房间成员 / 417 非等待阶段或操作者为房主
     */
    public void setReady(Session s, boolean ready) {
        synchronized (this) {
            checkMemberLocked(s);
            if (state != RoomState.WAITING) {
                throw new RequestException(RequestException.INVALID_STATE, "当前状态无法执行该操作");
            }
            if (host == s) {
                throw new RequestException(RequestException.INVALID_STATE, "当前状态无法执行该操作");
            }
            if (ready) {
                readyMembers.add(s);
            } else {
                readyMembers.remove(s);
            }
            broadcastRoomUpdateLocked();
        }
    }

    /**
     * 房主请求开始游戏（接口约定 §7.5）。
     *
     * <p>校验顺序：成员关系（414）→ 房主权限（415）→ 房间状态 WAITING（417）→
     * 人数在 {@code MIN_PLAYERS_TO_START} ~ {@code MAX_PLAYERS_PER_ROOM} 且所有非房主成员均已准备（416）。
     * 通过后：创建 {@link GameRoom}（成员按加入顺序 / 槽位、使用新生成的随机种子、地图由
     * {@code GameMap.createDefault(seed)} 生成）→ 状态置为 {@link RoomState#PLAYING} →
     * 向全体成员广播 {@code GAME_START|3000|180000} → 注册到共享 {@link GameScheduler}；
     * 随后在 Room 锁外回调已注册的 {@link GameStartListener}（过渡钩子，非唯一启动入口）。
     *
     * @param s 发起请求的会话
     * @throws RequestException 414 不是本房间成员 / 415 不是房主 / 417 非等待阶段 / 416 开局条件不满足
     */
    public void requestStart(Session s) {
        GameStartListener listener;
        synchronized (this) {
            checkMemberLocked(s);
            if (host != s) {
                throw new RequestException(RequestException.NOT_HOST, "只有房主可以开始游戏");
            }
            if (state != RoomState.WAITING) {
                throw new RequestException(RequestException.INVALID_STATE, "当前状态无法执行该操作");
            }
            if (members.size() < GameConfig.MIN_PLAYERS_TO_START
                    || members.size() > GameConfig.MAX_PLAYERS_PER_ROOM) {
                throw new RequestException(RequestException.CANNOT_START,
                        "无法开始：至少 2 人且所有其他玩家都已准备");
            }
            for (Session member : members) {
                if (member != host && !readyMembers.contains(member)) {
                    throw new RequestException(RequestException.CANNOT_START,
                            "无法开始：至少 2 人且所有其他玩家都已准备");
                }
            }
            final long generation = gameGeneration + 1;
            cancelReturnTimeoutLocked();
            List<Member> gameMembers = new ArrayList<>(members.size());
            for (Session member : members) {
                gameMembers.add(new Member(member.getPlayerId(), member.getName()));
            }
            long seed = lobbyManager.nextGameSeed();
            RoundListener gameListener = new RoundListener() {
                @Override
                public void broadcast(Message msg) {
                    broadcastGameMessage(generation, msg);
                }

                @Override
                public void onRoundOver(RoundResult result) {
                    Room.this.onRoundOver(generation, result);
                }
            };
            GameRoom game = new GameRoom(gameMembers, seed, gameListener);
            gameGeneration = generation;
            gameRoom = game;
            state = RoomState.PLAYING;
            returned.clear();
            Message start = new Message(MessageType.GAME_START,
                    String.valueOf(GameConfig.COUNTDOWN_MS),
                    String.valueOf(GameConfig.ROUND_TIME_LIMIT_MS));
            broadcastLocked(start);
            GameScheduler scheduler = lobbyManager.getGameScheduler();
            if (scheduler != null) {
                scheduler.register(game);
            }
            listener = gameStartListener;
        }
        // 过渡钩子：锁外回调，不影响 GameRoom 已正式创建并注册
        if (listener != null) {
            listener.onGameStart(this);
        }
    }

    /**
     * 房间聊天广播（接口约定 §5.1 / §5.2）。
     *
     * <p>仅本房间成员可发言，任意房间状态均允许。校验文本：非空白、不超过
     * {@code GameConfig.MAX_CHAT_LENGTH}（100）个字符、不包含字段分隔符 {@code '|'} 或控制字符，
     * 否则抛出 405。校验通过后向房间内所有成员（含发送者本人）广播
     * {@code CHAT|from|name|text}。
     *
     * @param s    发送者会话
     * @param text 聊天文本
     * @throws RequestException 414 不是本房间成员 / 405 文本为空、超长或含非法字符
     */
    public void broadcastChat(Session s, String text) {
        synchronized (this) {
            validateChatText(text);
            checkMemberLocked(s);
            Message msg = new Message(MessageType.CHAT,
                    String.valueOf(s.getPlayerId()), s.getName(), text);
            broadcastLocked(msg);
        }
    }

    /**
     * 校验聊天文本：非空白、不超过 {@code GameConfig.MAX_CHAT_LENGTH}（100）个字符、
     * 不包含字段分隔符 {@code '|'} 或控制字符。
     *
     * @param text 待校验的聊天文本
     * @throws RequestException 405 文本为空、超长或含非法字符
     */
    public static void validateChatText(String text) {
        if (!isValidChatText(text)) {
            throw new RequestException(RequestException.MESSAGE_TOO_LONG,
                    "消息内容不合法或超过 " + GameConfig.MAX_CHAT_LENGTH + " 字");
        }
    }

    /**
     * 输入事件入口（S-05 路由层转交，S-06 接入当前 {@link GameRoom} 输入队列）。
     *
     * <p>由 {@code MessageRouter} 在房间处于 {@link RoomState#PLAYING} 时调用，非阻塞地投递到当前
     * {@link GameRoom#enqueueInput(int, Message)}；倒计时阶段事件由 GameRoom 在 tick 开头丢弃、不缓存。
     * 当前无对局实例时静默忽略。
     *
     * @param playerId 操作者玩家编号（取自会话，不信任报文）
     * @param msg      客户端输入消息（{@code MOVE} / {@code BOMB}）
     */
    public void deliverInput(int playerId, Message msg) {
        GameRoom current = gameRoom;
        if (current != null) {
            current.enqueueInput(playerId, msg);
        }
    }

    /**
     * 结算后返回房间（接口约定 §7.5）。
     *
     * <p>仅 {@link RoomState#RESULT} 状态的本房间成员可调用（否则 417）；标记已返回，
     * 当所有当前成员均已返回时调用 {@link #resetToWaiting()}。S-12 将在此基础上接入结算超时任务。
     *
     * @param s 操作的成员
     * @throws RequestException 414 不是本房间成员 / 417 非 RESULT 状态
     */
    public void backToRoom(Session s) {
        synchronized (this) {
            checkMemberLocked(s);
            if (state != RoomState.RESULT) {
                throw new RequestException(RequestException.INVALID_STATE, "当前状态无法执行该操作");
            }
            returned.add(s);
            if (returned.size() >= members.size()) {
                resetToWaitingLocked();
            }
        }
    }

    /**
     * 回合结束回调（S-11/S-12，接口约定 §7.5）：仅对当前对局代次且房间仍处于
     * {@link RoomState#PLAYING} 时生效；状态置为 {@link RoomState#RESULT}，清空已返回集合，
     * 广播 {@code GAME_OVER|reason|winner|stats} 一次，随后立即广播一次 {@code ROOM_UPDATE}
     * 同步成员变化，并登记 {@link GameConfig#RETURN_TIMEOUT_MS} 返回超时任务（由共享
     * {@link GameScheduler} 驱动，到期仍在 RESULT 则 {@link #resetToWaiting()}）。重复回调忽略。
     *
     * @param result 回合结算结果
     */
    public void onRoundOver(RoundResult result) {
        synchronized (this) {
            onRoundOverLocked(gameGeneration, result);
        }
    }

    /**
     * 房间重置为等待状态（接口约定 §7.5 / S-12，幂等）：取消结算返回超时、状态置为
     * {@link RoomState#WAITING}、清空全部准备与已返回状态、取消并丢弃当前 {@link GameRoom}、
     * 递增对局代次并向房间内所有成员广播一次 {@code ROOM_UPDATE}（房主保持当前身份）。
     */
    public synchronized void resetToWaiting() {
        resetToWaitingLocked();
    }

    // ==================== 内部辅助（均在持有 Room 锁时调用） ====================

    /** 校验会话是本房间当前成员，否则抛出 414。 */
    private void checkMemberLocked(Session s) {
        if (s == null || s.getRoom() != this || !members.contains(s)) {
            throw new RequestException(RequestException.NOT_IN_ROOM, "你不在任何房间中");
        }
    }

    /** 重置为等待状态（需持有 Room 锁）；已处于 WAITING 时不重复广播。 */
    private void resetToWaitingLocked() {
        cancelReturnTimeoutLocked();
        if (state == RoomState.WAITING) {
            return;
        }
        state = RoomState.WAITING;
        readyMembers.clear();
        returned.clear();
        gameGeneration++;
        GameRoom old = gameRoom;
        gameRoom = null;
        if (old != null) {
            old.cancel();
        }
        broadcastRoomUpdateLocked();
    }

    /** 取消并清空当前结算返回超时任务（需持有 Room 锁；幂等）。 */
    private void cancelReturnTimeoutLocked() {
        if (returnTimeout != null) {
            returnTimeout.cancel();
            returnTimeout = null;
        }
    }

    /** 登记结算返回超时任务（需持有 Room 锁）：由共享 GameScheduler 按注入时钟驱动，不新建常驻线程。 */
    private void scheduleReturnTimeoutLocked(long generation) {
        cancelReturnTimeoutLocked();
        GameScheduler scheduler = lobbyManager.getGameScheduler();
        if (scheduler == null) {
            return;
        }
        returnTimeout = scheduler.scheduleTimeout(() -> handleReturnTimeout(generation),
                GameConfig.RETURN_TIMEOUT_MS);
    }

    /** 返回超时到期回调（调度线程/手动 tick）：仍在 RESULT 且代次未变时自动回到 WAITING。 */
    private void handleReturnTimeout(long generation) {
        synchronized (this) {
            if (generation != gameGeneration || state != RoomState.RESULT) {
                return;
            }
            returnTimeout = null;
            resetToWaitingLocked();
        }
    }

    /**
     * 对局结束回调（由 {@link GameRoom} 的监听器在调度线程内调用）：校验当前对局代次与房间状态，
     * 状态 PLAYING → RESULT、清空已返回集合，并广播 {@code GAME_OVER}（不广播 {@code ROOM_UPDATE}）。
     */
    private void onRoundOver(long generation, RoundResult result) {
        synchronized (this) {
            onRoundOverLocked(generation, result);
        }
    }

    /** 回合结束处理（需持有 Room 锁）：代次不匹配、非 PLAYING 或结果为空时忽略。 */
    private void onRoundOverLocked(long generation, RoundResult result) {
        if (result == null || generation != gameGeneration || state != RoomState.PLAYING) {
            return;
        }
        state = RoomState.RESULT;
        returned.clear();
        Message gameOver = new Message(MessageType.GAME_OVER,
                result.reason(), String.valueOf(result.winnerId()), result.stats());
        broadcastLocked(gameOver);
        // S-12：GAME_OVER 后立即广播一次 ROOM_UPDATE 同步成员变化（客户端仍停留结算界面）
        broadcastRoomUpdateLocked();
        scheduleReturnTimeoutLocked(generation);
    }

    /**
     * 对局广播回调（由 {@link GameRoom} 在调度线程内调用）：仅对当前代次的房间状态把消息
     * {@code send} 入队给房间内全体成员；已取消/重置的旧对局的迟到消息按代次丢弃。
     */
    private void broadcastGameMessage(long generation, Message msg) {
        List<Session> targets;
        synchronized (this) {
            if (generation != gameGeneration) {
                return;
            }
            targets = new ArrayList<>(members);
        }
        for (Session member : targets) {
            member.getConnection().send(msg);
        }
    }

    /** 构造 ROOM_JOINED / ROOM_UPDATE 报文。 */
    private Message buildRoomMessageLocked(MessageType type) {
        return new Message(type,
                String.valueOf(roomId),
                roomName,
                String.valueOf(host == null ? 0 : host.getPlayerId()),
                encodePlayersLocked());
    }

    /** 向所有成员广播 ROOM_UPDATE。 */
    private void broadcastRoomUpdateLocked() {
        broadcastLocked(buildRoomMessageLocked(MessageType.ROOM_UPDATE));
    }

    /** 向当前所有成员发送消息（仅入队，不阻塞）。 */
    private void broadcastLocked(Message msg) {
        for (Session member : members) {
            member.getConnection().send(msg);
        }
    }

    /** 生成 players 字段：{@code id:name:ready;...}（按加入顺序，房主 ready 恒为 0）。 */
    private String encodePlayersLocked() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < members.size(); i++) {
            Session m = members.get(i);
            if (i > 0) {
                sb.append(';');
            }
            sb.append(m.getPlayerId()).append(':')
                    .append(m.getName()).append(':')
                    .append(m != host && readyMembers.contains(m) ? '1' : '0');
        }
        return sb.toString();
    }

    /** 聊天文本校验：非空白、字符数不超过上限、不含 '|' 与控制字符。 */
    private static boolean isValidChatText(String text) {
        if (text == null || text.trim().isEmpty()) {
            return false;
        }
        if (text.codePointCount(0, text.length()) > GameConfig.MAX_CHAT_LENGTH) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '|' || Character.isISOControl(ch)) {
                return false;
            }
        }
        return true;
    }
}
