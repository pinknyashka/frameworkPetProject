package ru.framework2d.logic.players;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import ru.framework2d.core.ComponentsHandler;
import ru.framework2d.core.Engine;
import ru.framework2d.core.Entity;
import ru.framework2d.core.Property;
import ru.framework2d.core.TagOptions;
import ru.framework2d.data.Bool;
import ru.framework2d.data.DataInterface;
import ru.framework2d.data.Text;
import ru.framework2d.data.Vector3;
import ru.framework2d.logic.grids.CellGrid;
import ru.framework2d.logic.grids.LogicalGrid;
import ru.framework2d.physics.collisions.circles.PhysicalCircle;
import ru.framework2d.testsupport.TestSupport;

import java.util.ArrayList;

/**
 * The minimal computer player: a component linked to one {@link LogicalPlayer} that picks a random
 * own checker and a random opponent checker, then commits the attack vector the way a drag shot
 * does.
 */
public class LogicalComputerTest {

	private HandlerPlayers players;

	@Before
	public void setUp() {
		TestSupport.bootstrapEngine();
		TestSupport.resetIntervalPhysics();
		players = new HandlerPlayers();
	}

	@After
	public void tearDown() {
		players = null;
		TestSupport.resetIntervalPhysics();
	}

	private LogicalPlayer player(String name) {
		TagOptions options = new TagOptions(LogicalPlayer.SHORT_CLASS_NAME);
		options.lstPropertys.add(new Property("name", new Text(name)));
		return (LogicalPlayer) players.createComponent(new Entity(name), options);
	}

	private LogicalOwnership ownership(String entityName, String ownerName) {
		TagOptions options = new TagOptions(LogicalOwnership.SHORT_CLASS_NAME);
		options.lstPropertys.add(new Property("ownerName", new Text(ownerName)));
		return (LogicalOwnership) players.createComponent(new Entity(entityName), options);
	}

	private LogicalComputer computer(String playerName) {
		TagOptions options = new TagOptions(LogicalComputer.SHORT_CLASS_NAME);
		options.lstPropertys.add(new Property("playerName", new Text(playerName)));
		return (LogicalComputer) players.createComponent(new Entity("bot"), options);
	}

	private <T extends DataInterface> T signal(T value, DataInterface field) {
		value.setContext(field.getContext());
		return value;
	}

	@Test
	public void computerLinksToThePlayerNamedInItsAttributes() {
		LogicalPlayer p2 = player("p2");
		LogicalComputer computer = computer("p2");

		assertSame(p2, computer.player);
		assertTrue(players.lstComputers.contains(computer));
	}

	@Test
	public void computerParsedBeforeItsPlayerIsLinkedWhenThePlayerArrives() {
		LogicalComputer computer = computer("p1");
		assertNull(computer.player);

		LogicalPlayer p1 = player("p1");
		assertSame(p1, computer.player);
	}

	@Test
	public void attackVectorPointsFromTheOwnCheckerToTheOpponentChecker() {
		LogicalPlayer p2 = player("p2");
		LogicalOwnership own = ownership("black1", "p2");
		LogicalPlayer p1 = player("p1");
		LogicalOwnership enemy = ownership("white1", "p1");

		own.position.set(10, 10, 0);
		enemy.position.set(20, 10, 0);

		LogicalComputer computer = computer("p2");
		RecordingImpulses recorder = new RecordingImpulses();
		computer.attackDirect.lstLinkedHandlers.add(recorder);

		assertTrue(computer.playTurn(players));

		assertEquals(1, computer.attacksPlayed);
		assertEquals(1d, computer.attackDirect.getX(), 0.000001);
		assertEquals(0d, computer.attackDirect.getY(), 0.000001);
		assertSame(own.entity, recorder.object);
		assertSame(computer.attackDirect, recorder.data);
	}

	@Test
	public void computerPowerScalesTheNormalisedAttackVector() {
		player("p2");
		LogicalOwnership own = ownership("black1", "p2");
		player("p1");
		LogicalOwnership enemy = ownership("white1", "p1");

		own.position.set(0, 0, 0);
		enemy.position.set(0, 30, 0);

		LogicalComputer computer = computer("p2");
		computer.power.value = 0.5f;

		assertTrue(computer.playTurn(players));
		assertEquals(0d, computer.attackDirect.getX(), 0.000001);
		assertEquals(0.5d, computer.attackDirect.getY(), 0.000001);
	}

	@Test
	public void disabledComputerDoesNotAttack() {
		player("p2");
		ownership("black1", "p2");
		player("p1");
		ownership("white1", "p1");

		LogicalComputer computer = computer("p2");
		computer.isEnabled.value = false;

		assertFalse(computer.playTurn(players));
		assertEquals(0, computer.attacksPlayed);
	}

	@Test
	public void computerWithoutOpponentsDoesNotAttack() {
		player("p2");
		ownership("black1", "p2");

		LogicalComputer computer = computer("p2");

		assertFalse(computer.playTurn(players));
		assertEquals(0, computer.attacksPlayed);
	}

	@Test
	public void computerWaitsForTheRespawnAndOpensTheRoundItWon() {
		LogicalPlayer p2 = player("p2");
		LogicalOwnership black = ownership("black1", "p2");
		LogicalPlayer p1 = player("p1");
		LogicalOwnership white = ownership("white1", "p1");

		black.position.set(20, 10, 0);
		white.position.set(10, 10, 0);

		LogicalComputer computer = computer("p2");
		computer.delayMillis = 0L;
		RecordingImpulses recorder = new RecordingImpulses();
		computer.attackDirect.lstLinkedHandlers.add(recorder);

		// p2 wins the round while p1's only checker is off the board, so there is no target yet
		players.transferData(white.entity, signal(new Bool(false), white.isExist));
		players.transferData(p2.entity, signal(new Bool(false), p2.isInProgress));

		assertTrue(p2.gotAccess.value);
		assertEquals(0, computer.attacksPlayed);
		assertTrue(computer.pendingTurn);

		// the respawn brings the target back; the computer must use it without a human action
		players.transferData(white.entity, signal(new Bool(true), white.isExist));

		assertEquals(1, computer.attacksPlayed);
		assertFalse(computer.pendingTurn);
		assertSame(black.entity, recorder.object);
	}

	@Test
	public void computerWaitsForItsDelayBeforeAttacking() {
		LogicalPlayer p1 = player("p1");
		LogicalOwnership white = ownership("white1", "p1");
		LogicalPlayer p2 = player("p2");
		LogicalOwnership black = ownership("black1", "p2");
		LogicalComputer computer = computer("p2");

		white.position.set(10, 10, 0);
		black.position.set(20, 10, 0);

		RecordingImpulses recorder = new RecordingImpulses();
		computer.attackDirect.lstLinkedHandlers.add(recorder);

		// p1's action ends and the turn goes to p2, but the computer must think first
		players.transferData(white.entity,
				signal(new Bool(false), white.isCurrentlyControlled));
		players.transferData(p1.entity, signal(new Bool(false), p1.isInProgress));

		assertTrue(p2.gotAccess.value);
		assertTrue(computer.pendingTurn);
		assertTrue(computer.actionDueMillis > System.currentTimeMillis());
		assertEquals(0, computer.attacksPlayed);

		// the scheduler loop polls the delay; make it look expired instead of sleeping
		computer.actionDueMillis = System.currentTimeMillis() - 1L;
		assertTrue("the players handler must stay in the scheduler loop while waiting",
				players.haveWork());
		players.startWork(0);

		assertEquals(1, computer.attacksPlayed);
		assertFalse(computer.pendingTurn);
		assertSame(black.entity, recorder.object);
	}

	@Test
	public void computerActsOnlyWhenThePlayersHandlerHandsItTheTurn() {
		LogicalPlayer p1 = player("p1");
		LogicalOwnership white = ownership("white1", "p1");
		LogicalPlayer p2 = player("p2");
		LogicalOwnership black = ownership("black1", "p2");
		LogicalComputer computer = computer("p2");
		computer.delayMillis = 0L;

		white.position.set(10, 10, 0);
		black.position.set(20, 10, 0);

		RecordingImpulses recorder = new RecordingImpulses();
		computer.attackDirect.lstLinkedHandlers.add(recorder);

		// p1's action ends: the settle hands the turn to p2, whose computer attacks at once
		players.transferData(white.entity,
				signal(new Bool(false), white.isCurrentlyControlled));
		players.transferData(p1.entity, signal(new Bool(false), p1.isInProgress));

		assertTrue(p2.gotAccess.value);
		assertEquals(1, computer.attacksPlayed);
		assertSame(black.entity, recorder.object);
	}

	@Test
	public void computerPicksItsCheckerFromTheLargestCluster() {
		LogicalPlayer p2 = player("p2");
		LogicalOwnership ownA = ownership("black1", "p2");
		LogicalOwnership ownB = ownership("black2", "p2");
		LogicalOwnership ownC = ownership("black3", "p2");
		LogicalOwnership ownD = ownership("black4", "p2");
		LogicalOwnership ownE = ownership("black5", "p2");

		LogicalPlayer p1 = player("p1");
		LogicalOwnership enemy = ownership("white1", "p1");

		LogicalGrid grid = addGrid(8, 8, 10);

		// a diagonal chain of three neighbours and, far away, a chain of two
		place(ownA, grid.cells[1][1]);
		place(ownB, grid.cells[2][2]);
		place(ownC, grid.cells[3][3]);
		place(ownD, grid.cells[6][6]);
		place(ownE, grid.cells[7][7]);
		place(enemy, grid.cells[4][4]);

		LogicalComputer computer = computer("p2");
		RecordingImpulses recorder = new RecordingImpulses();
		computer.attackDirect.lstLinkedHandlers.add(recorder);

		ArrayList<Entity> biggest = new ArrayList<Entity>();
		biggest.add(ownA.entity);
		biggest.add(ownB.entity);
		biggest.add(ownC.entity);

		for (int attempt = 0; attempt < 40; attempt++) {
			assertTrue(computer.playTurn(players));
			assertTrue("the computer must use the three checkers of the largest cluster, not "
					+ recorder.object.name,
					biggest.contains(recorder.object));
		}
	}

	@Test
	public void computerOnAMapWithoutAGridStillAttacks() {
		player("p2");
		LogicalOwnership own = ownership("black1", "p2");
		player("p1");
		LogicalOwnership enemy = ownership("white1", "p1");

		own.position.set(0, 0, 0);
		enemy.position.set(30, 0, 0);

		LogicalComputer computer = computer("p2");
		RecordingImpulses recorder = new RecordingImpulses();
		computer.attackDirect.lstLinkedHandlers.add(recorder);

		assertTrue(computer.playTurn(players));
		assertSame(own.entity, recorder.object);
	}

	@Test
	public void computerIgnoresATargetHiddenBehindAnotherChecker() {
		LogicalPlayer p2 = player("p2");
		LogicalOwnership shooter = ownership("black1", "p2");
		LogicalOwnership blocker = ownership("black2", "p2");
		LogicalPlayer p1 = player("p1");
		LogicalOwnership hidden = ownership("white1", "p1");
		LogicalOwnership visible = ownership("white2", "p1");

		shooter.position.set(0, 0, 0);
		blocker.position.set(10, 0, 0);
		hidden.position.set(20, 0, 0);
		visible.position.set(0, 40, 0);

		// the blocker already acted this turn, so it cannot be the shooter but still blocks the line
		blocker.isControlled.value = false;

		addCircle(shooter);
		addCircle(blocker);
		addCircle(hidden);
		addCircle(visible);

		LogicalComputer computer = computer("p2");
		RecordingImpulses recorder = new RecordingImpulses();
		computer.attackDirect.lstLinkedHandlers.add(recorder);

		for (int attempt = 0; attempt < 20; attempt++) {
			assertTrue(computer.playTurn(players));
			assertSame(shooter.entity, recorder.object);
			assertEquals("the closer hidden target must be skipped", 0d,
					computer.attackDirect.getX(), 0.000001);
			assertEquals("the farther visible target must be attacked", 1d,
					computer.attackDirect.getY(), 0.000001);
		}
	}

	@Test
	public void computerTakesTheClosestTargetWhenEveryRouteIsBlocked() {
		LogicalPlayer p2 = player("p2");
		LogicalOwnership shooter = ownership("black1", "p2");
		LogicalOwnership xBlocker = ownership("black2", "p2");
		LogicalOwnership yBlocker = ownership("black3", "p2");
		LogicalPlayer p1 = player("p1");
		LogicalOwnership farTarget = ownership("white1", "p1");
		LogicalOwnership nearTarget = ownership("white2", "p1");

		shooter.position.set(0, 0, 0);
		xBlocker.position.set(10, 0, 0);
		yBlocker.position.set(0, 10, 0);
		farTarget.position.set(40, 0, 0);
		nearTarget.position.set(0, 20, 0);

		xBlocker.isControlled.value = false;
		yBlocker.isControlled.value = false;

		addCircle(shooter);
		addCircle(xBlocker);
		addCircle(yBlocker);
		addCircle(farTarget);
		addCircle(nearTarget);

		LogicalComputer computer = computer("p2");
		RecordingImpulses recorder = new RecordingImpulses();
		computer.attackDirect.lstLinkedHandlers.add(recorder);

		for (int attempt = 0; attempt < 20; attempt++) {
			assertTrue(computer.playTurn(players));
			assertSame(shooter.entity, recorder.object);
			assertEquals("the closest blocked target must be attacked", 0d,
					computer.attackDirect.getX(), 0.000001);
			assertEquals(1d, computer.attackDirect.getY(), 0.000001);
		}
	}

	@Test
	public void computerSwitchesToAnotherCheckerWhenTheFirstOneIsBlind() {
		LogicalPlayer p2 = player("p2");
		LogicalOwnership blind = ownership("black1", "p2");
		LogicalOwnership clear = ownership("black2", "p2");
		LogicalOwnership blocker = ownership("black3", "p2");
		LogicalPlayer p1 = player("p1");
		LogicalOwnership enemy = ownership("white1", "p1");

		blind.position.set(0, 0, 0);
		blocker.position.set(10, 0, 0);
		enemy.position.set(20, 0, 0);
		clear.position.set(0, 20, 0);

		blocker.isControlled.value = false;

		addCircle(blind);
		addCircle(clear);
		addCircle(blocker);
		addCircle(enemy);

		LogicalComputer computer = computer("p2");
		RecordingImpulses recorder = new RecordingImpulses();
		computer.attackDirect.lstLinkedHandlers.add(recorder);

		double diagonal = Math.sqrt(20d * 20d + 20d * 20d);

		for (int attempt = 0; attempt < 20; attempt++) {
			assertTrue(computer.playTurn(players));
			assertSame("the checker without a clear line must not shoot", clear.entity,
					recorder.object);
			assertEquals(20d / diagonal, computer.attackDirect.getX(), 0.000001);
			assertEquals(-20d / diagonal, computer.attackDirect.getY(), 0.000001);
		}
	}

	@Test
	public void computerTriesASmallerClusterWhenTheBiggerOneIsBlind() {
		LogicalPlayer p2 = player("p2");
		LogicalOwnership ownA = ownership("black1", "p2");
		LogicalOwnership ownB = ownership("black2", "p2");
		LogicalOwnership ownC = ownership("black3", "p2");
		LogicalOwnership blocker = ownership("black4", "p2");
		LogicalPlayer p1 = player("p1");
		LogicalOwnership enemy = ownership("white1", "p1");

		LogicalGrid grid = addGrid(8, 8, 10);

		//two neighbours whose line to the enemy is covered by the blocker, and a lone one below
		place(ownA, grid.cells[0][3]);
		place(ownB, grid.cells[1][3]);
		place(blocker, grid.cells[4][3]);
		place(ownC, grid.cells[0][7]);
		place(enemy, grid.cells[7][3]);

		blocker.isControlled.value = false;

		addCircle(ownA);
		addCircle(ownB);
		addCircle(ownC);
		addCircle(blocker);
		addCircle(enemy);

		LogicalComputer computer = computer("p2");
		RecordingImpulses recorder = new RecordingImpulses();
		computer.attackDirect.lstLinkedHandlers.add(recorder);

		double length = Math.sqrt(70d * 70d + 40d * 40d);

		for (int attempt = 0; attempt < 20; attempt++) {
			assertTrue(computer.playTurn(players));
			assertSame("the lone checker with a clear line must shoot instead of the bigger cluster",
					ownC.entity, recorder.object);
			assertEquals(70d / length, computer.attackDirect.getX(), 0.000001);
			assertEquals(-40d / length, computer.attackDirect.getY(), 0.000001);
		}
	}

	private void addCircle(LogicalOwnership ownership) {
		PhysicalCircle circle = new PhysicalCircle();
		circle.position.set(ownership.position.x.value, ownership.position.y.value, 0);
		circle.radius.value = 2;
		ownership.entity.addComponent(circle);
	}

	private LogicalGrid addGrid(int columns, int rows, double cellSize) {
		Entity entity = new Entity("grid");
		LogicalGrid grid = new LogicalGrid();
		grid.columnsNumber.value = columns;
		grid.rowsNumber.value = rows;
		grid.cells = new CellGrid[columns][rows];
		grid.size.x.value = columns * cellSize;
		grid.size.y.value = rows * cellSize;
		grid.setCellsParams();

		entity.addComponent(grid);
		Engine.getEntityStorage().lstEntities.add(entity);

		return grid;
	}

	private void place(LogicalOwnership ownership, CellGrid cell) {
		ownership.position.set(cell.position.getX(), cell.position.getY(), 0);
	}

	private static class RecordingImpulses extends ComponentsHandler {

		private Entity object;
		private Vector3 data;

		@Override
		public boolean transferData(Entity object, DataInterface data) {
			if (!(data instanceof Vector3)) return false;
			this.object = object;
			this.data = (Vector3) data;
			return true;
		}
	}
}
