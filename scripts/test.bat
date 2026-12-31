@echo off
setlocal
cd /d "%~dp0\.."

call scripts\build.bat
if errorlevel 1 exit /b 1

set "FAILED=0"
set "CP=out;out-test"

echo ========================================
echo Running test classes
echo ========================================
for %%T in (bnb.common.GameConfigTest bnb.common.MessageTest bnb.common.MapCodecTest bnb.server.net.ClientConnectionTest bnb.server.net.ConnectionRegistryTest bnb.server.net.MessageRouterTest bnb.server.ServerMainTest bnb.server.lobby.LobbyManagerTest bnb.server.lobby.LoginFlowTest bnb.server.lobby.RoomTest bnb.server.game.GameRoomTest bnb.server.game.GameSchedulerTest bnb.server.game.GameIntegrationTest bnb.server.game.GameMapTest bnb.server.game.PlayerMovementTest bnb.server.game.BombManagerTest bnb.server.game.ExplosionSystemTest bnb.server.game.ItemManagerTest bnb.server.game.RoundJudgeTest bnb.server.game.GameOverTest bnb.server.lobby.RoomRoundOverTest bnb.client.ClientMainTest bnb.client.net.GameClientTest bnb.client.ui.MainFrameTest bnb.client.ui.LoginPanelTest bnb.client.ui.LobbyPanelTest bnb.client.ui.RoomPanelTest bnb.client.state.ClientGameStateTest bnb.client.state.InputStateTest bnb.client.ui.GamePanelTest bnb.client.ui.MainFrameGameStateTest bnb.client.ui.ResultPanelTest bnb.client.ui.MainFrameResultTest bnb.client.ui.UiFontsTest bnb.client.ui.BoardRendererTest bnb.client.ui.GameBeepControllerTest bnb.client.ui.GameRulesPanelTest bnb.client.ui.PickupHighlightTest bnb.client.ui.BackgroundMusicTest bnb.server.EndToEndFlowTest) do (
  echo --- %%T ---
  java -Dfile.encoding=UTF-8 -cp "%CP%" %%T
  if errorlevel 1 set "FAILED=1"
)

echo ========================================
echo Running self-test mains
echo ========================================
echo --- bnb.common.Message ---
java -Dfile.encoding=UTF-8 -cp out bnb.common.Message
if errorlevel 1 set "FAILED=1"
echo --- bnb.common.MapCodec ---
java -Dfile.encoding=UTF-8 -cp out bnb.common.MapCodec
if errorlevel 1 set "FAILED=1"

echo ========================================
if "%FAILED%"=="1" (
  echo [FAILED] Some tests failed. See output above.
  exit /b 1
)
echo [PASSED] All tests passed.
exit /b 0
