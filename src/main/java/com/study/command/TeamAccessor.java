package com.study.command;

import java.io.IOException;
import java.util.List;

public interface TeamAccessor {
    List<TeamSummary> list();

    String info(String name) throws IOException;

    void delete(String name, boolean force) throws IOException;
    default void stop(String name) throws IOException { throw new IOException("Team stop unavailable"); }

    record TeamSummary(String name, String backend, int members, int active) {
    }
}
