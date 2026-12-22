package main

import "fmt"

// performanceMods is the fixed local performance engine bundled in the offline
// package. The installer copies these jars into the instance mods folder only
// for local mode; LAN offload mode leaves them inactive because Sodium owns
// terrain rendering and overwrites the vanilla renderSectionLayer method.
//
// Every entry is pinned to an exact Modrinth file, size and SHA-1.
var performanceMods = []fileSpec{
	{
		URL:    "https://cdn.modrinth.com/data/AANobbMI/versions/npJ9iftz/sodium-neoforge-0.8.15%2Bmc1.21.1.jar",
		Path:   "instance/minecraft/performance-mods/sodium-neoforge-0.8.15+mc1.21.1.jar",
		SHA1:   "68c5a80d9b4d9a11ff585862cc2ad4b5d44f1d2e",
		Size:   1298426,
		Source: "performance mod Sodium 0.8.15",
	},
	{
		URL:    "https://cdn.modrinth.com/data/gvQqBUqZ/versions/DDUrRVCA/lithium-neoforge-0.15.4%2Bmc1.21.1.jar",
		Path:   "instance/minecraft/performance-mods/lithium-neoforge-0.15.4+mc1.21.1.jar",
		SHA1:   "97212e45c963730bbfc7c44780df99317814c21b",
		Size:   774220,
		Source: "performance mod Lithium 0.15.4",
	},
	{
		URL:    "https://cdn.modrinth.com/data/uXXizFIs/versions/x7kQWVju/ferritecore-7.0.3-neoforge.jar",
		Path:   "instance/minecraft/performance-mods/ferritecore-7.0.3-neoforge.jar",
		SHA1:   "9563692efb708b6b568df27a01ec52f6311928ef",
		Size:   121559,
		Source: "performance mod FerriteCore 7.0.3",
	},
	{
		URL:    "https://cdn.modrinth.com/data/nmDcB62a/versions/bxqTIGhS/modernfix-neoforge-5.28.0%2Bmc1.21.1.jar",
		Path:   "instance/minecraft/performance-mods/modernfix-neoforge-5.28.0+mc1.21.1.jar",
		SHA1:   "394ceee6751bb4139972337828d6b2fb61272a85",
		Size:   643128,
		Source: "performance mod ModernFix 5.28.0",
	},
	{
		URL:    "https://cdn.modrinth.com/data/5ZwdcRci/versions/EJzmEPZV/ImmediatelyFast-NeoForge-1.6.15%2B1.21.1.jar",
		Path:   "instance/minecraft/performance-mods/ImmediatelyFast-NeoForge-1.6.15+1.21.1.jar",
		SHA1:   "f991166f7c82b493481c876e3c83c9fac4159671",
		Size:   368896,
		Source: "performance mod ImmediatelyFast 1.6.15",
	},
	{
		URL:    "https://cdn.modrinth.com/data/NNAgCjsB/versions/pp9lpd91/entityculling-neoforge-1.12.3-mc1.21.1.jar",
		Path:   "instance/minecraft/performance-mods/entityculling-neoforge-1.12.3-mc1.21.1.jar",
		SHA1:   "70b0e98f8f44c7b2d00d9249a2c88b07ae2cf604",
		Size:   1526850,
		Source: "performance mod EntityCulling 1.12.3",
	},
	{
		URL:    "https://cdn.modrinth.com/data/51shyZVL/versions/ucyxnpWe/moreculling-neoforge-1.21.1-1.0.11.jar",
		Path:   "instance/minecraft/performance-mods/moreculling-neoforge-1.21.1-1.0.11.jar",
		SHA1:   "ea5ea2c826af8d8d4682d6cd867acb8e8ea983e7",
		Size:   337255,
		Source: "performance mod MoreCulling 1.0.11",
	},
	{
		URL:    "https://cdn.modrinth.com/data/9s6osm5g/versions/hKRoaPL6/cloth-config-15.0.166-neoforge.jar",
		Path:   "instance/minecraft/performance-mods/cloth-config-15.0.166-neoforge.jar",
		SHA1:   "f884a24fd4ff2f6ad94bc6524e5a03611f4eeb28",
		Size:   1164704,
		Source: "performance mod dependency Cloth Config 15.0.166",
	},
	{
		URL:    "https://cdn.modrinth.com/data/LQ3K71Q1/versions/T238FZpQ/dynamic-fps-3.11.4%2Bminecraft-1.21.0-neoforge.jar",
		Path:   "instance/minecraft/performance-mods/dynamic-fps-3.11.4+minecraft-1.21.0-neoforge.jar",
		SHA1:   "35b17e95b2b65930116ccc83e0cc358ac1bfcf9e",
		Size:   220193,
		Source: "performance mod Dynamic FPS 3.11.4",
	},
}

func validatePerformanceMods(specs []fileSpec) error {
	seen := make(map[string]bool, len(specs))
	for _, spec := range specs {
		if spec.URL == "" || spec.Path == "" {
			return fmt.Errorf("performance mod has an empty URL or path")
		}
		if len(spec.SHA1) != 40 {
			return fmt.Errorf("%s has an invalid SHA-1", spec.Path)
		}
		if spec.Size <= 0 {
			return fmt.Errorf("%s has an invalid size", spec.Path)
		}
		if seen[spec.Path] {
			return fmt.Errorf("duplicate performance mod path %s", spec.Path)
		}
		seen[spec.Path] = true
	}
	return nil
}
