# TikTok Chunk Changer

TikTok LIVE chat names a block, and the 16×16×16 section you’re standing in turns into it.

## Build
1. Create an empty GitHub repo and push these files (include the `.github` folder).
2. Open **Actions**, wait for **build**, then download `windows-app` and `fabric-mod`.

## Install
1. Install Fabric Loader for 1.21.11.
2. Put the jar and Fabric API (1.21.11) in your `mods` folder.
3. Open a **test world**, then run the exe.
4. Pick the monitor, drag a box around the chat, press **Start**.
5. In game, type `/chunkchanger confirm`. `/chunkchanger undo` restores the last cube.

## Settings (`config/chunkchanger.properties`, reopen the world after editing)
- `confirm=false` applies blocks automatically.
- `airPocket=true` stops you being buried.
- `minY`, `maxY` limit the height.
- `player=` picks a player on a server (default: first online).

The server must run on the same PC as the app.

## Limits
Undo holds one cube, is lost when the world closes, and does not restore chest contents or signs.

## Troubleshooting
- **Connection error:** open a world first; check nothing else uses port 25599.
- **Game pauses when you click elsewhere:** press F3+P.
- **Bad OCR:** enlarge the TikTok chat and select only the messages. Keep it visible.
- **Messages ignored:** the message must be just the block name. The same user can repeat a block after it has been off screen for 60 seconds.
- **Black preview:** turn off capture protection or HDR and try again.
