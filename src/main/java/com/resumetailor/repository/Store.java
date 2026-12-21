package com.resumetailor.repository;

import com.resumetailor.config.AppProperties;
import com.resumetailor.domain.model.AiRun;
import com.resumetailor.domain.model.Application;
import com.resumetailor.domain.model.Fact;
import com.resumetailor.domain.model.Job;
import com.resumetailor.domain.model.Profile;
import com.resumetailor.domain.model.ResumeVersion;
import com.resumetailor.domain.model.Role;
import com.resumetailor.domain.model.Session;
import com.resumetailor.domain.model.Skill;
import com.resumetailor.domain.model.User;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static com.resumetailor.repository.DynamoTable.n;
import static com.resumetailor.repository.DynamoTable.s;

/** All tables. Repositories own the keys; services never build DynamoDB keys themselves. */
@Component
public class Store {

    public final DynamoTable<User> users;
    public final DynamoTable<Session> sessions;
    public final DynamoTable<Profile> profiles;
    public final DynamoTable<Role> roles;
    public final DynamoTable<Fact> facts;
    public final DynamoTable<Skill> skills;
    public final DynamoTable<Job> jobs;
    public final DynamoTable<ResumeVersion> resumes;
    public final DynamoTable<Application> applications;
    public final DynamoTable<AiRun> runs;

    private final DynamoDbClient db;

    public Store(DynamoDbClient db, JsonMapper json, AppProperties props) {
        this.db = db;
        String p = props.dynamo().tablePrefix();
        users = new DynamoTable<>(db, json, p, Tables.USERS, User.class, User::email, null, null);
        sessions = new DynamoTable<>(db, json, p, Tables.SESSIONS, Session.class, Session::sessionId, null,
                v -> Map.of("expiresAt", n(v.expiresAt()), "currentHash", s(v.currentHash())));
        profiles = new DynamoTable<>(db, json, p, Tables.PROFILE, Profile.class, Profile::userId, null, null);
        roles = new DynamoTable<>(db, json, p, Tables.ROLES, Role.class, Role::userId, Role::roleId, null);
        facts = new DynamoTable<>(db, json, p, Tables.FACTS, Fact.class, Fact::userId, Fact::factId, null);
        skills = new DynamoTable<>(db, json, p, Tables.SKILLS, Skill.class, Skill::userId, Skill::slug, null);
        jobs = new DynamoTable<>(db, json, p, Tables.JOBS, Job.class, Job::userId, Job::jobId,
                v -> Map.of("v", n(v.version())));
        resumes = new DynamoTable<>(db, json, p, Tables.RESUME_VERSIONS, ResumeVersion.class, ResumeVersion::jobKey,
                ResumeVersion::versionId, null);
        applications = new DynamoTable<>(db, json, p, Tables.APPLICATIONS, Application.class, Application::userId,
                Application::applicationId, null);
        runs = new DynamoTable<>(db, json, p, Tables.AI_RUNS, AiRun.class, AiRun::userId, AiRun::runId,
                v -> Map.of("status", s(v.status()), "updatedAt", n(v.updatedAt().toEpochMilli()),
                        "expiresAt", n(v.expiresAt())));
    }

    /** All-or-nothing write. @return false when a condition failed. */
    public boolean transact(List<TransactWriteItem> items) {
        if (items.isEmpty()) {
            return true;
        }
        try {
            db.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(items).build());
            return true;
        } catch (TransactionCanceledException e) {
            return false;
        }
    }

    /** Condition: the job item still has this version. */
    public static DynamoTable.Condition jobVersion(long version) {
        return new DynamoTable.Condition("v = :v", Map.of(), Map.of(":v", n(version)));
    }
}
