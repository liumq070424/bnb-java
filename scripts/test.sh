#!/usr/bin/env bash
# 一键测试：先编译，再运行全部测试类与自测入口；任一失败则退出码非 0
set -u
cd "$(dirname "$0")/.."

bash scripts/build.sh || exit 1

case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) SEP=";" ;;
  *) SEP=":" ;;
esac

FAILED=0
run() {
  echo "--- $* ---"
  "$@" || FAILED=1
}

echo "========================================"
echo "运行测试类"
echo "========================================"
for T in bnb.common.GameConfigTest bnb.common.MessageTest bnb.common.MapCodecTest \
         bnb.server.net.ClientConnectionTest bnb.server.net.ConnectionRegistryTest bnb.server.net.MessageRouterTest \
         bnb.server.ServerMainTest \
         bnb.server.lobby.LobbyManagerTest bnb.server.lobby.LoginFlowTest bnb.server.lobby.RoomTest \
         bnb.server.game.GameRoomTest bnb.server.game.GameSchedulerTest bnb.server.game.GameIntegrationTest \
         bnb.server.game.GameMapTest bnb.server.game.PlayerMovementTest bnb.server.game.BombManagerTest \
         bnb.server.game.ExplosionSystemTest bnb.server.game.ItemManagerTest \
         bnb.server.game.RoundJudgeTest bnb.server.game.GameOverTest bnb.server.lobby.RoomRoundOverTest \
         bnb.client.ClientMainTest bnb.client.net.GameClientTest bnb.client.ui.MainFrameTest \
         bnb.client.ui.LoginPanelTest bnb.client.ui.LobbyPanelTest bnb.client.ui.RoomPanelTest \
         bnb.client.state.ClientGameStateTest bnb.client.state.InputStateTest \
         bnb.client.ui.GamePanelTest bnb.client.ui.MainFrameGameStateTest \
         bnb.client.ui.ResultPanelTest bnb.client.ui.MainFrameResultTest \
         bnb.client.ui.UiFontsTest bnb.client.ui.BoardRendererTest bnb.client.ui.GameBeepControllerTest \
         bnb.client.ui.GameRulesPanelTest bnb.client.ui.PickupHighlightTest bnb.client.ui.BackgroundMusicTest \
         bnb.server.EndToEndFlowTest; do
  run java -Dfile.encoding=UTF-8 -cp "out${SEP}out-test" "$T"
done

echo "========================================"
echo "运行自测入口"
echo "========================================"
run java -Dfile.encoding=UTF-8 -cp out bnb.common.Message
run java -Dfile.encoding=UTF-8 -cp out bnb.common.MapCodec

echo "========================================"
if [ "$FAILED" -ne 0 ]; then
  echo "[失败] 存在未通过的测试，请查看上方输出。"
  exit 1
fi
echo "[通过] 全部测试通过。"
exit 0
