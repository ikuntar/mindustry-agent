package ai.probe;

import arc.util.serialization.Jval;
import mindustry.Vars;
import mindustry.core.GameState;

/** Action handlers split out of the probe command dispatch. */
final class MetaActions {
    private final ProbeMod mod;

    MetaActions(ProbeMod mod) {
        this.mod = mod;
    }

    void handleSetGamePaused(ProbeMod.Command command, Jval request, String op) {
        if (request.get("paused") == null || !request.get("paused").isBoolean()) {
            mod.replyError(command, "bad_request", "set_game_paused requires boolean paused");
            return;
        }
        handlePauseResume(command, request, request.getBool("paused", false) ? "pause" : "resume");
    }

    void handlePauseResume(ProbeMod.Command command, Jval request, String op) {
        boolean wantPaused = "pause".equals(op);
        if (!Vars.state.isGame()) {
            mod.replyError(command, "no_game", "No game is running");
            return;
        }
        if (Vars.state.rules == null || Vars.state.rules.pauseDisabled) {
            mod.replyError(command, "pause_disabled", "Pause is disabled by the current rules");
            return;
        }
        boolean changed = Vars.state.isPaused() != wantPaused;
        if (changed) {
            Vars.state.set(wantPaused
                    ? GameState.State.paused
                    : GameState.State.playing);
            mod.pausedState = wantPaused;
            mod.lastPaused = wantPaused;
            mod.pauseKnown = true;
            mod.addEvent(wantPaused ? "game_pause" : "game_resume",
                    Jval.newObject().put("paused", wantPaused)
                            .put("tick", Vars.state.tick)
                            .put("source", "api"));
        }
        mod.reply(command, Jval.newObject()
                .put("paused", wantPaused)
                .put("changed", changed));
    }

    void handleHello(ProbeMod.Command command, Jval request, String op) {
        mod.reply(command, Jval.newObject()
                .put("protocol", ProbeMod.PROTOCOL_VERSION)
                .put("version", ProbeMod.VERSION)
                .put("port", ProbeMod.PORT)
                .put("dataPort", ProbeMod.DATA_PORT)
                .put("dataBaseUrl", mod.dataBaseUrl)
                .put("requireAuth", mod.requireAuth)
                .put("requireWriter", mod.requireWriter));
    }

    void handlePing(ProbeMod.Command command, Jval request, String op) {
        mod.reply(command, Jval.newObject()
                .put("pong", true)
                .put("protocol", ProbeMod.PROTOCOL_VERSION)
                .put("version", ProbeMod.VERSION)
                .put("tick", Vars.state.tick));
    }

    void handleRotateDataToken(ProbeMod.Command command, Jval request, String op) {
        // Debug/security helper: invalidate the old read-only data token and
        // publish the new one through the 0600 discovery file.
        ProbeMod.DataTokenState next = mod.rotateDataToken(true);
        mod.reply(command, Jval.newObject()
                .put("dataToken", next.token)
                .put("dataTokenExpires", next.expires)
                .put("dataBaseUrl", mod.dataBaseUrl));
    }
}
