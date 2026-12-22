LAN Render offline kit for Minecraft 1.21.1 + NeoForge 21.1.268 + LanRender 0.2.0
Built by the LAN Render Kit Android app. The Windows 11 PC does not need internet.
The LanRender mod now contains its own custom engine. No extra performance mods are installed.

WHAT IS IN THIS FOLDER
  prism-pack.tar          Offline package for Prism Launcher on the Lubuntu laptop (libraries, assets, Java 21, LanRender mod with custom engine)
  prism-offline.exe       Package server for Windows
  START-HERE.bat          Starts the package server
  lanrender-receiver.exe  LAN Render render receiver for the Windows 11 PC
  run-receiver.bat        Starts the render receiver

STEP 1 - WINDOWS 11 PC (no internet needed)
  Copy the kit ZIP here and unzip it. Double-click START-HERE.bat.
  If Windows Firewall asks, allow access on private networks. Keep the window open.
  The window shows a LAN address (for example http://192.168.1.50:25571) and two commands.
  For local play with the custom engine and no receiver, add --local-engine to the bash command.

STEP 2 - LUBUNTU LAPTOP (A8-6410, same LAN or Wi-Fi)
  This is the laptop that runs Prism and the LanRender mod. Close Prism Launcher.
  Open a terminal on the Lubuntu laptop and run the two commands from the Windows 11 PC window:
    curl -fsSL http://WINDOWS-PC-IP:25571/install-a8.sh -o install-a8.sh
    bash install-a8.sh
  The script downloads about 1.1 GB from the Windows 11 PC and sets up Prism on the Lubuntu laptop.
  It also builds the last NeoForge client files on the Lubuntu laptop with Java 21. No internet is needed.
  If the instance already exists, add --replace-instance to reinstall it.

STEP 3 - PLAY
  LAN offload: on the Windows 11 PC, double-click run-receiver.bat. Keep that window open too.
  On the Lubuntu laptop: start Prism Launcher, select "LAN Render 1.21.1", open Launch, click Launch Offline.
  Open a single-player world. The Windows 11 PC does the render calculations and sends the finished chunk mesh to the Lubuntu laptop.
  Custom local engine (no receiver): install on the Lubuntu laptop with --local-engine.
  Start Prism Launcher, select "LAN Render 1.21.1", open Launch, click Launch Offline, and open a world.
  The LanRender custom engine draws the terrain without the Windows 11 PC. Video quality is not lowered.
  No frame rate is guaranteed on the A8-6410.

TOKEN
  The default token is change-me. If you set LANRENDER_TOKEN for START-HERE.bat or pass
  -token to prism-offline.exe, use the same token for run-receiver.bat and the Lubuntu laptop installer.
