package com.study.team;
import java.io.IOException;
@FunctionalInterface
public interface TeamMutation<T> {
    Change<T> apply(TeamSnapshot current) throws IOException;
    record Change<T>(TeamSnapshot snapshot, T value) {}
}
