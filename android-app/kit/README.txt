LAN Render offline kit for Minecraft 1.21.1 + NeoForge 21.1.268 + LanRender 0.2.0
Built by the LAN Render Kit Android app. The Windows laptop does not need internet.

WHAT IS IN THIS FOLDER
  prism-pack.tar          Offline package for Prism Launcher (libraries, assets, Java 21, LanRender mod)
  prism-offline.exe       Package server for Windows
  START-HERE.bat          Starts the package server
  lanrender-receiver.exe  LAN Render render receiver for Windows
  run-receiver.bat        Starts the render receiver

STEP 1 - LAPTOP (Windows 11, no internet needed)
  Unzip this whole folder. Double-click START-HERE.bat.
  If Windows Firewall asks, allow access on private networks. Keep the window open.
  The window shows a LAN address (for example http://192.168.1.50:25571) and two commands.

STEP 2 - A8 PC (Lubuntu, same LAN or Wi-Fi)
  Close Prism Launcher. Open a terminal and run the two commands from the laptop window:
    curl -fsSL http://LAPTOP-IP:25571/install-a8.sh -o install-a8.sh
    bash install-a8.sh
  The script downloads about 1.1 GB from the laptop and sets up the instance.
  It also builds the last NeoForge client files on the A8 with Java 21. No internet is needed.
  If the instance already exists, add --replace-instance to reinstall it.

STEP 3 - PLAY
  On the laptop: double-click run-receiver.bat. Keep that window open too.
  On the A8: start Prism Launcher, select "LAN Render 1.21.1", open Launch, click Launch Offline.
  Open a single-player world.

TOKEN
  The default token is change-me. If you set LANRENDER_TOKEN for START-HERE.bat or pass
  -token to prism-offline.exe, use the same token for run-receiver.bat and the A8 installer.
