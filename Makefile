.PHONY: help check test-java test-unit test-immunity docs-check

help:
	@echo "Targets: check, test-java, test-unit, test-immunity, docs-check"

check: test-java test-unit test-immunity docs-check

test-java:
	@mkdir -p out/test-classes
	@javac --release 11 -d out/test-classes \
		src/com/ooxxcc/hypertweaks/PinyinHelper.java \
		src/com/ooxxcc/hypertweaks/carwith/AppFilterPolicy.java \
		src/com/ooxxcc/hypertweaks/carwith/CarLinkDexResolver.java \
		src/com/ooxxcc/hypertweaks/search/SmartScoreEngine.java \
		src/com/ooxxcc/hypertweaks/nfc/CardRingRouter.java \
		src/com/ooxxcc/hypertweaks/ancs/AncsPolicy.java \
		tests/PinyinHelperTest.java \
		tests/AppFilterPolicyTest.java \
		tests/CarLinkDexResolverTest.java \
		tests/SmartScoreEngineTest.java \
		tests/CardRingRouterTest.java \
		tests/AncsPolicyTest.java
	@java -cp out/test-classes com.ooxxcc.hypertweaks.PinyinHelperTest
	@java -cp out/test-classes com.ooxxcc.hypertweaks.carwith.AppFilterPolicyTest
	@java -cp out/test-classes com.ooxxcc.hypertweaks.carwith.CarLinkDexResolverTest
	@java -cp out/test-classes com.ooxxcc.hypertweaks.search.SmartScoreEngineTest
	@java -cp out/test-classes com.ooxxcc.hypertweaks.nfc.CardRingRouterTest
	@java -cp out/test-classes com.ooxxcc.hypertweaks.ancs.AncsPolicyTest

test-unit:
	python3 -m unittest discover -s tests -p "test_*.py" -v

test-immunity:
	@bash -n build.sh
	@if [ -d .git ]; then \
		for p in .env out/HyperTweaks.apk out/keystore.jks .envs/config/build.env; do \
			git -c core.excludesFile=/dev/null check-ignore -q "$$p" || { echo "NOT IGNORED: $$p"; exit 1; }; \
		done; \
	else \
		python3 -c 'from pathlib import Path; gi=Path(".gitignore").read_text(); req=["/.envs/",".env","out/","*.apk","*.jks"]; miss=[r for r in req if r not in gi]; assert not miss, miss'; \
	fi && echo "test-immunity OK"

docs-check:
	python3 -c 'from pathlib import Path; req=["README.md","README.en.md","LICENSE","NOTICE","SECURITY.md","CONTRIBUTING.md","CHANGELOG.md","ROADMAP.md","CODE_OF_CONDUCT.md","Makefile","docs/INDEX.md","docs/assets/architecture-overview.svg"]; missing=[f for f in req if not Path(f).is_file()]; assert not missing, missing; print("docs-check OK")'
