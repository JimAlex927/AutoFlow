package com.auto.master.agent;

/** Local idle scheduling only: never validates or delays a planned device action. */
final class AgentIdleWaiter {
    private int emptyRounds;
    void actionExecuted() { emptyRounds = 0; }

    long nextInterval(long baselineMs) {
        long interval = Math.max(0, baselineMs) * (1L << Math.min(2, emptyRounds));
        emptyRounds = Math.min(2, emptyRounds + 1);
        return Math.min(60000, interval);
    }

    void await(AgentContinuousOptions options, AgentEngine.Control control,
               AgentEngine.Environment environment, AgentEngine.Observation observation) throws Exception {
        long notBefore = options.nowMs.getAsLong() + nextInterval(options.idleModelIntervalMs);
        while (true) {
            long revision = control.checkpoint();
            sleep(options, control, Math.max(1000, Math.min(60000, options.pollMs)));
            if (revision != control.checkpoint()) return;
            try {
                if (environment.hasMeaningfulChange(observation) && options.nowMs.getAsLong() >= notBefore) return;
            } catch (AgentEngine.ObservationInvalidated ignored) { return; }
        }
    }

    static void sleep(AgentContinuousOptions options, AgentEngine.Control control, long ms) throws Exception {
        for (long left = ms; left > 0; left -= 100) {
            control.checkpoint();
            options.timing.sleep(Math.min(100, left));
        }
        control.checkpoint();
    }
}
