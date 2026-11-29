package procomp.core.project;

import procomp.Assert;
import procomp.core.common.DomainError;
import procomp.core.common.Result;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class EnvProvenanceTest {

    public static void testServiceBuildAndGatewayEnvProvenanceMasking() {
        String configJson = """
            {
              "project": "demo",
              "envFiles": [".env"],
              "defaults": {
                "env": {
                  "DEFAULT_LITERAL": "from-defaults",
                  "OVERRIDDEN_FROM_ENV": "literal-wins"
                }
              },
              "builders": {
                "maven": {
                  "command": ["mvn", "package"],
                  "env": {
                    "MAVEN_OPTS": "-Xmx512m",
                    "BUILD_TOKEN": "Bearer ${env:HOST_BUILD_SECRET}"
                  }
                }
              },
              "runtimes": {
                "java": {
                  "command": ["java", "-jar", "app.jar"],
                  "env": {
                    "SPRING_PROFILES_ACTIVE": "local-{{service}}",
                    "AUTH_HEADER": "Bearer ${env:HOST_API_KEY}"
                  }
                }
              },
              "gateway": {
                "type": "wiremock",
                "port": 9090,
                "command": ["java", "-jar", "wiremock.jar"],
                "env": {
                  "GW_MODE": "local",
                  "GW_SECRET": "${env:HOST_GW_SECRET}"
                }
              },
              "services": {
                "orders": {
                  "runtime": "java",
                  "builder": "maven",
                  "workingDir": ".",
                  "port": 8081
                }
              }
            }
            """;

        Path configPath = Path.of("/proj/procomp.json");
        Path envPath = Path.of("/proj/.env");
        Map<Path, String> files = Map.of(
            envPath,
            "DB_PASSWORD=super-secret-db\nOVERRIDDEN_FROM_ENV=secret-from-dot-env\n"
        );
        Map<String, String> hostEnv = Map.of(
            "HOST_API_KEY", "sk-live-999",
            "HOST_BUILD_SECRET", "build-secret-123",
            "HOST_GW_SECRET", "gw-secret-456"
        );

        Result<Project, DomainError> res = ProjectResolver.resolve(
            configPath,
            configJson,
            path -> Result.ok(Optional.ofNullable(files.get(path.normalize()))),
            hostEnv
        );
        Assert.assertTrue(res.isOk(), "Expected resolve ok, got: " + res);
        Project project = ((Result.Ok<Project, DomainError>) res).value();

        ServiceDefinition orders = project.service("orders").orElseThrow();
        Map<String, String> svcDisplay = orders.env().displayValues();
        Assert.assertEquals("from-defaults", svcDisplay.get("DEFAULT_LITERAL"), "defaults.env literal shown");
        Assert.assertEquals("local-orders", svcDisplay.get("SPRING_PROFILES_ACTIVE"), "template literal shown");
        Assert.assertEquals("literal-wins", svcDisplay.get("OVERRIDDEN_FROM_ENV"), "procomp.json literal overrides .env taint");
        Assert.assertEquals("<masked:.env>", svcDisplay.get("DB_PASSWORD"), ".env value masked");
        Assert.assertEquals("<masked:host-env:HOST_API_KEY>", svcDisplay.get("AUTH_HEADER"), "${env:...} interpolated value masked");
        Assert.assertEquals("Bearer sk-live-999", orders.env().asMap().get("AUTH_HEADER"), "raw value still resolved for OS spawn");
        Assert.assertFalse(orders.env().toString().contains("super-secret-db"), "toString must never leak values");
        Assert.assertFalse(orders.env().toString().contains("sk-live-999"), "toString must never leak host secrets");

        ServiceBuildConfig buildCfg = orders.buildConfig().orElseThrow();
        Map<String, String> buildDisplay = buildCfg.env().displayValues();
        Assert.assertEquals("-Xmx512m", buildDisplay.get("MAVEN_OPTS"), "builder literal shown");
        Assert.assertEquals("<masked:.env>", buildDisplay.get("DB_PASSWORD"), "build .env value masked");
        Assert.assertEquals("<masked:host-env:HOST_BUILD_SECRET>", buildDisplay.get("BUILD_TOKEN"), "build host-env ref masked");
        Assert.assertEquals(
            List.of("HOST_BUILD_SECRET"),
            ((EnvProvenance.HostEnvRef) buildCfg.env().provenanceOf("BUILD_TOKEN")).hostVarNames(),
            "hostVarNames tracked"
        );

        GatewayDefinition gw = project.gateway().orElseThrow();
        Map<String, String> gwDisplay = gw.env().displayValues();
        Assert.assertEquals("local", gwDisplay.get("GW_MODE"), "gateway literal shown");
        Assert.assertEquals("<masked:.env>", gwDisplay.get("DB_PASSWORD"), "gateway .env masked");
        Assert.assertEquals("<masked:host-env:HOST_GW_SECRET>", gwDisplay.get("GW_SECRET"), "gateway host-env ref masked");
    }
}
