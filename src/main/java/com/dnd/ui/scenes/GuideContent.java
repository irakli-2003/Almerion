package com.dnd.ui.scenes;

import com.dnd.ui.i18n.UiTranslator;

import java.util.List;
import java.util.Locale;

/** The text of the GM guide. Button names are quoted exactly as they appear in the app. */
final class GuideContent {
    record Topic(String title, List<String> paragraphs) {
        /** True when every word of {@code query} appears in the topic, in English or the current language. */
        boolean matches(String query) {
            StringBuilder all = new StringBuilder(title).append(' ').append(UiTranslator.text(title));
            for (String p : paragraphs) all.append(' ').append(p).append(' ').append(UiTranslator.text(p));
            String haystack = all.toString().toLowerCase(Locale.ROOT);
            for (String word : query.trim().toLowerCase(Locale.ROOT).split("\\s+")) {
                if (!haystack.contains(word)) return false;
            }
            return true;
        }
    }

    private GuideContent() {}

    private static Topic topic(String title, String... paragraphs) {
        return new Topic(title, List.of(paragraphs));
    }

    static final List<Topic> TOPICS = List.of(
        topic("Your first game, step by step",
            "1. Create a character for each player with “Create Character” in the Players section.",
            "2. Click “📜 Open Storyline”, then “New File”, and write what happens in your first session.",
            "3. In the session text, use “Insert Map” to link a battle map. Double-click the link to open the battle.",
            "4. Invite your players and connect each of them to a character. See “Players and members”.",
            "5. On game day, click “📡 Host Session” and choose how players follow the game. See “Hosting for players”.",
            "Each of these steps has its own topic in this guide."),
        topic("Players and members",
            "“👥 Members” shows everyone in the campaign. Send your friends the join code from there, or invite them by account code with “Invite to campaign” in the campaign list.",
            "People who used the join code appear under “Waiting to join”. Click “Accept as Player” to let them in.",
            "To connect a player to a character, click “Characters” beside their name and choose the sheet.",
            "A character with no linked account and no password is free. Players without a character can read the free sheets to choose one, but they never see your GM notes. Set a password on a character to hide it from them.",
            "Only the campaign's author can promote or remove other GMs."),
        topic("Characters and level-ups",
            "“Create Character” opens a wizard with eight steps, from race to summary. Every choice is explained when you select it.",
            "Click a character's card on the GM page to open and edit the whole sheet.",
            "Give experience with “★ XP” in the session editor's Manage Players panel. You can reward the whole party or only some players.",
            "When players choose a level-up, it waits under “Level-up requests”. Nothing changes on the character until you accept it.",
            "To change what classes gain as they level up, open “Class Upgrade Trees” in Worldbuilding."),
        topic("Storyline and session notes",
            "“📜 Open Storyline” holds your session files. Use folders for chapters, and drag files to change their order.",
            "Double-click a file to edit it. “Read-Aloud” marks text to read to your players, and “GM Note” marks text only for you.",
            "“Insert Map” and “Insert Info” add links. Double-click a map link to open that battle.",
            "“Manage Players” keeps every character beside your notes, so you can change health, items and effects while you read.",
            "“GM lore book” is for world secrets and facts that do not belong to one session."),
        topic("Maps and the map editor",
            "Open “Maps” in Worldbuilding and click “New”. Start from an empty grid or a template such as a tavern, cave or temple.",
            "Every place belongs to a world map, so you also choose the square where the new map is pinned.",
            "In the editor, add pictures with “+ Add Layer”, draw shapes, place tokens and mark walls. Black squares cannot be entered.",
            "“Transparency Toggle” decides whether a square blocks sight. “Night” shortens how far characters see.",
            "“Save Map” keeps your changes. “Open in Battle” opens the map in the battle window exactly as you see it now."),
        topic("World map and travel",
            "“World Map” shows where every place is. Double-click a pin to open that place.",
            "“📍 Link Location” connects a square to a map. Drag a pin to move it.",
            "“🚩 Move Party” places the party's flag, so you always know where the group is.",
            "“＋ New World Map...” adds another continent, region or underworld. World maps can be linked to each other.",
            "If a place has no pin, a warning at the top lets you put it on the map."),
        topic("Running a battle",
            "Open a map link in your notes, or open a map and click “Run Battle”.",
            "1. Click “＋ Add Token”, choose creatures and click squares to place them.",
            "2. “Roll NPCs” rolls initiative for your creatures. Type the players' rolls in “Enter Initiative...”.",
            "3. “Next Turn ▸” goes to the next living creature and counts the rounds.",
            "4. Click a token to see its sheet, attack, cast spells, and use “Damage” or “Heal”.",
            "Drag a token to move it by the rules. To put it anywhere, select it and right-click an empty square.",
            "“Rest...” gives the whole party a short or long rest."),
        topic("What players see on the map",
            "“📽 Projector” shows the entire map on a second screen, including hidden areas and tokens. Use it only when nothing on the map is secret.",
            "Live maps on the web are different: each player sees only what their own character can see.",
            "On the web map, the player whose turn it is sees how far they can still move. Squares in complete darkness are left out, so walls and hidden tokens stay secret.",
            "That player can also click a square, or drag over an area, to show where they want to go. Everyone sees the gold highlight. Clicking it again removes it, and it disappears when the turn ends."),
        topic("Hosting for players",
            "“📡 Host Session” has three ways to share the game. You can use more than one at once.",
            "Local network: everyone is in one place. Give each character a password, click “Start local session” and share the link. Players open it in a browser and need no account.",
            "Over the internet: players use this app. Click “Start internet session”, and members can then click “Join Live Session”.",
            "Live maps on the web: players sign in on the Almerion website and follow the shared map. Choose the map and how players connect, then switch hosting on. “Stop hosting” ends it.",
            "The ● beside “📡 Host Session” means a local or internet session is running. Keep the app open while you host."),
        topic("Music and sounds",
            "Music plays on this computer only. Players do not hear it through the app.",
            "Open “Music Panel” and click “★ Starter pack” to download free playlists, ambience and sound effects.",
            "“+ Add audio files...” adds your own music. Links to YouTube or Spotify cannot be used.",
            "The combat playlist starts when initiative is rolled. A map can also have its own playlist.",
            "In your notes, “Sound Cue” adds a cue that you double-click to play."),
        topic("Worldbuilding",
            "Every list works the same way: “New” adds an entry, and “View / Edit” or a double-click opens it.",
            "NPCs, monsters and beasts can be placed on maps. Items, spells and effects can be given to characters.",
            "Point at a spell or item anywhere in the app to read its description.",
            "“Stats & Skills” changes the statistics your campaign uses."),
        topic("Backups and undoing mistakes",
            "“Action history” lists recent changes to the campaign and can undo them.",
            "“Restore points” keeps copies of the campaign on this computer. Create one before a big change.",
            "“Export Complete Campaign...” in the campaign list saves everything to one file. Keep a copy on another drive.",
            "“Import Complete Campaign...” brings such a file back, also on another computer."),
        topic("Several computers and co-GMs",
            "In the campaign list, link your GitHub account, select the campaign and click “Sync with GitHub...”. The account is free and the campaign stays private.",
            "On the other computer, link the account and click “Get Campaign from GitHub...”.",
            "After that, changes are downloaded when you open the campaign and uploaded while you play and when you leave.",
            "Wait for the sync to finish before you turn off the computer."),
        topic("Printing",
            "“🖨 Print Character Sheets” saves one PDF per character in your Downloads folder.",
            "Health, spell slots and other values that change during play are empty boxes to fill in with a pencil."),
        topic("Keyboard shortcuts",
            "Ctrl+S saves the session file and Ctrl+F searches in it.",
            "Esc deselects a token, cancels the current tool and closes the projector.",
            "Delete removes the selected object in the map editor.",
            "In search boxes, type part of a name and press Enter to take the first result."));
}