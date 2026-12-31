package com.dnd.web;

import com.dnd.data.BattleTurns;
import com.dnd.data.CampaignRepositories;
import com.dnd.data.JsonMappers;
import com.dnd.lan.LanSheet;
import com.dnd.model.character.PlayerCharacter;
import com.dnd.web.CompanionServer.FreeCharacter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** Player actions for one hosted map: turn highlights and the sheets of characters nobody has taken. */
public final class CompanionPlayers implements CompanionServer.PlayerActions {
    private final Path campaignRoot;
    private final String mapId;
    private final CharacterAssignments assignments;
    private final ObjectMapper mapper = JsonMappers.create();

    public CompanionPlayers(Path campaignRoot, String mapId, CharacterAssignments assignments) {
        this.campaignRoot = campaignRoot;
        this.mapId = mapId;
        this.assignments = assignments;
    }

    @Override
    public boolean highlight(String characterId, CompanionWorld.Area area) {
        return area == null ? BattleTurns.clearHighlight(campaignRoot, characterId)
            : BattleTurns.highlight(campaignRoot, characterId, mapId, area.x(), area.y(), area.width(), area.height());
    }

    @Override
    public synchronized List<FreeCharacter> freeCharacters() {
        CampaignRepositories repos = new CampaignRepositories(campaignRoot);
        List<FreeCharacter> out = new ArrayList<>();
        for (PlayerCharacter pc : free(repos)) {
            var race = pc.getRaceId() == null ? null : repos.races().getById(pc.getRaceId());
            var cls = pc.getClassId() == null ? null : repos.classes().getById(pc.getClassId());
            out.add(new FreeCharacter(pc.getId(), Objects.toString(pc.getName(), pc.getId()),
                race == null ? "" : race.getName(), cls == null ? "" : cls.getName(), Math.max(1, pc.getLevel())));
        }
        return out;
    }

    @Override
    public synchronized Optional<ObjectNode> freeSheet(String characterId) {
        CampaignRepositories repos = new CampaignRepositories(campaignRoot);
        return find(repos, characterId).map(pc -> {
            ObjectNode sheet = LanSheet.preview(pc, repos, "", s -> s, mapper);
            sheet.remove("id");
            return sheet;
        });
    }

    @Override
    public Optional<Path> freePortrait(String characterId) {
        return find(new CampaignRepositories(campaignRoot), characterId)
            .map(pc -> LanSheet.portraitFile(campaignRoot, pc.getImagePath()));
    }

    private Optional<PlayerCharacter> find(CampaignRepositories repos, String characterId) {
        return free(repos).stream().filter(pc -> characterId.equals(pc.getId())).findFirst();
    }

    private List<PlayerCharacter> free(CampaignRepositories repos) {
        Set<String> taken = assignments.all().stream().map(CharacterAssignments.Grant::characterId).collect(Collectors.toSet());
        return repos.players().list().stream()
            .filter(pc -> pc.getId() != null && pc.freeToBrowse() && !taken.contains(pc.getId())).toList();
    }
}
