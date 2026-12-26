package com.querydoctor.coordinator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.querydoctor.db.DatabaseException;
import com.querydoctor.db.DatabaseException.Kind;
import com.querydoctor.db.FakeDatabase;
import com.querydoctor.model.analysis.AnalysisStage;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A cancel can arrive before, during and after the time a session is attached. */
class AnalysisControlTest {

    private final List<AnalysisStage> stages = new ArrayList<>();
    private final AnalysisControl control = new AnalysisControl(stages::add);
    private final FakeDatabase server = new FakeDatabase();

    @Test
    void stagesAreReportedUntilTheCancel() throws Exception {
        control.enter(AnalysisStage.VALIDATE);
        control.cancel();
        assertEquals(Kind.CANCELLED,
                assertThrows(DatabaseException.class, () -> control.enter(AnalysisStage.CONNECT)).kind());
        assertEquals(List.of(AnalysisStage.VALIDATE), stages);
    }

    @Test
    void aCancelStopsTheAttachedSession() throws Exception {
        control.attach(server.ready());
        assertEquals(List.of(), server.log());
        control.cancel();
        assertEquals(List.of("CANCEL"), server.log());
    }

    /** Otherwise a cancel while connecting would be lost. */
    @Test
    void aSessionAttachedAfterTheCancelIsStoppedAtOnce() throws Exception {
        control.cancel();
        control.attach(server.ready());
        assertEquals(List.of("CANCEL"), server.log());
    }

    @Test
    void aSessionThatIsNoLongerAttachedIsLeftAlone() throws Exception {
        control.attach(server.ready());
        control.attach(null);
        control.cancel();
        assertEquals(List.of(), server.log());
    }
}
