LAN Render offline kit for Minecraft 1.21.1 + NeoForge 21.1.268 + LanRender 0.2.0
Built by the LAN Render Kit Android app. The Windows 11 PC does not need internet.
The LanRender mod now contains its own custom engine. No extra performance mods are installed.

WHAT IS IN THIS FOLDER
  prism-pack.tar          Offline package for Prism Launcher on the Lubuntu laptop (libraries, assets, Java 21, LanRender mod with custom engine)
  prism-offline.exe       Package server and pairing helper for Windows
  START-HERE.bat          Starts the render receiver and the package server together
  lanrender-receiver.exe  LAN Render render receiver for the Windows 11 PC
  run-receiver.bat        Starts only the render receiver (for later sessions)

STEP 1 - WINDOWS 11 PC (no internet needed)
  Copy the kit ZIP here and unzip it. Double-click START-HERE.bat.
  If Windows Firewall asks, allow access on private networks.
  One window now runs the render receiver (port 25570) and the package server (port 25571).
  Keep this window open while you play. It shows the one-line install command and the one-line --pair-only command for the Lubuntu laptop.

STEP 2 - LUBUNTU LAPTOP (A8-6410, same LAN or Wi-Fi)
  This is the laptop that runs Prism and the LanRender mod. Close Prism Launcher.
  Open a terminal on the Lubuntu laptop and run the install line from the Windows 11 PC window:
    curl -fsSL http://WINDOWS-PC-IP:25571/install-a8.sh -o install-a8.sh && bash install-a8.sh
  The script downloads about 1.1 GB from the Windows 11 PC and sets up Prism on the Lubuntu laptop.
  It pairs the instance with the Windows 11 PC automatically and builds the last NeoForge client files
  on the Lubuntu laptop with Java 21. No internet is needed.
  To use only the local engine (no receiver), add --local-engine to the bash command.

  Already have the "LAN Render 1.21.1" instance? Pair it without a download or reinstall:
    curl -fsSL http://WINDOWS-PC-IP:25571/install-a8.sh -o install-a8.sh && bash install-a8.sh --pair-only
  This keeps your worlds and settings. It changes only enabled, receiverHost, receiverPort and token.
  If lanrender.json is missing or cannot be read, the script writes a fresh config.

STEP 3 - PLAY
  On the Lubuntu laptop: start Prism Launcher, select "LAN Render 1.21.1", open Launch, click Launch Offline.
  Open a single-player world. The Windows 11 PC does the render calculations and sends the finished chunk mesh to the Lubuntu laptop.
  Keep the START-HERE.bat window open on the Windows 11 PC while you play.

  Local engine only: install with --local-engine, then start Prism and open a world.
  The LanRender custom engine draws the terrain without the Windows 11 PC. Video quality is not lowered.
  No frame rate is guaranteed on the A8-6410.

STEP 4 - LATER SESSIONS
  Double-click START-HERE.bat to start both the receiver and the package server again.
  The paired instance keeps using the same Windows 11 PC address and token.
  If the Windows 11 PC address changed, run START-HERE.bat and the --pair-only command again.

TOKEN
  The default token is change-me. To use your own token, set LANRENDER_TOKEN before START-HERE.bat.
  START-HERE.bat passes that same token to the receiver and writes it into the pairing command.
