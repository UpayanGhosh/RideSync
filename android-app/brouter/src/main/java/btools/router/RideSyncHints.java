package btools.router;

import java.util.ArrayList;
import java.util.List;

/** Typed access to BRouter's package-private maneuver results without reflection. */
public final class RideSyncHints {
    private RideSyncHints() {}
    public record Hint(int nodeIndex, int command, int exitNumber) {}
    public static double maxSnapMeters(OsmTrack track) {
        double result=0;
        if(track.matchedWaypoints!=null) {
            for(btools.mapaccess.MatchedWaypoint point:track.matchedWaypoints) result=Math.max(result,point.radius);
        }
        return result;
    }
    public static List<Hint> from(OsmTrack track) {
        List<Hint> result = new ArrayList<>();
        if (track.voiceHints != null) {
            for (VoiceHint hint : track.voiceHints.list) {
                result.add(new Hint(hint.indexInTrack, hint.cmd, hint.getExitNumber()));
            }
        }
        return result;
    }
}
