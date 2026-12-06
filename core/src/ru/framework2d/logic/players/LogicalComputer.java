package ru.framework2d.logic.players;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Random;

import ru.framework2d.compat.Log;
import ru.framework2d.core.Component;
import ru.framework2d.core.Engine;
import ru.framework2d.core.Entity;
import ru.framework2d.core.EntityStorage;
import ru.framework2d.data.Bool;
import ru.framework2d.data.Fractional;
import ru.framework2d.data.Position3;
import ru.framework2d.data.Text;
import ru.framework2d.data.Vector3;
import ru.framework2d.logic.LogicalInterface;
import ru.framework2d.logic.grids.CellGrid;
import ru.framework2d.logic.grids.LogicalGrid;
import ru.framework2d.physics.PhysicalInterface;
import ru.framework2d.physics.collisions.circles.PhysicalCircle;

/**
 * A minimal computer player.
 *
 * The component lives next to the {@link LogicalPlayer} it controls in the same entity and is
 * linked to that player by {@link #playerName}. When the players handler passes the turn to the
 * linked player, the computer picks a checker of its side that belongs to the largest cluster of
 * own checkers standing within one board square of each other and tries them from the biggest
 * cluster down: the first checker that has a clear line to an enemy checker shoots at it. Only when
 * none of its checkers can see an enemy does the preferred checker attack the closest enemy anyway.
 * {@link #attackDirect} is aimed from the shooter to the chosen enemy and committed.
 *
 * The map aliases {@code attackDirect} to the physics {@code directImpulse} context. That is the
 * same context the touch shot and the unit-class action signal use, so the commit starts the
 * checker's movement, opens the turn action and lets the usual settle/rotation finish the turn.
 * The component itself has no turn model: it only answers "play now" and then waits for the next
 * hand over.
 */
public class LogicalComputer extends LogicalInterface {

	public final static String SHORT_CLASS_NAME = "computer";

	@Override
	public String getShortClassName() {
		return SHORT_CLASS_NAME;
	}

	/** Name of the {@link LogicalPlayer} this computer controls. */
	public Text playerName = new Text("");

	public Bool isEnabled = new Bool(true);

	/** Length of the impulse vector after normalisation; 1 is a full-strength drag shot. */
	public Fractional power = new Fractional(1);

	/** Committed with the {@code directImpulse} context by the map; see the class comment. */
	public Vector3 attackDirect = new Vector3();

	/** Resolved by {@link HandlerPlayers}; null until both the player and the computer exist. */
	public LogicalPlayer player;

	/** Number of attacks this computer has committed; useful for smoke checks and tests. */
	public int attacksPlayed = 0;

	/** Pause between receiving the turn and committing the attack. */
	public long delayMillis = 1000L;

	/**
	 * True while the linked player owns the turn but this computer has not committed its attack
	 * yet: it is either inside its thinking delay or has no sighted opponent. A round win hands the
	 * turn over before the respawn trigger has put the losing checkers back on the desk, so the
	 * opening turn of the new round also waits here.
	 */
	public boolean pendingTurn = false;

	/** Wall-clock time when the thinking delay has passed and the attack may be committed. */
	long actionDueMillis = 0L;

	/** True only for a turn handed over by round settlement, when the respawn is still running. */
	boolean waitingForRoundStart = false;

	private static final String LOG_TAG = "Logical";

	private final Random random = new Random();

	/** Called by {@link HandlerPlayers} after the linked player has received control. */
	boolean playTurn(HandlerPlayers players) {
		if (!isEnabled.value || players == null || player == null) return false;

		ArrayList <LogicalOwnership> ownCheckers = controlledCheckers();
		ArrayList <LogicalOwnership> enemyCheckers = opponentCheckers(players);

		if (ownCheckers.isEmpty() || enemyCheckers.isEmpty()) {
			Log.w(LOG_TAG, getComputerName() + ": no attack possible for "
					+ player.name.value + " (own=" + ownCheckers.size()
					+ ", enemy=" + enemyCheckers.size() + ");");
			return false;
		}

		ArrayList <ArrayList <LogicalOwnership>> groups = groupsByPreference(ownCheckers);

		LogicalOwnership own = null;
		LogicalOwnership enemy = null;

		//a checker of the biggest cluster with a clear shot wins; otherwise the next cluster is
		//tried, so a smaller cluster is used before any blocked shot is taken
		for (ArrayList <LogicalOwnership> group : groups) {
			ArrayList <LogicalOwnership> order = new ArrayList <LogicalOwnership>(group);
			Collections.shuffle(order, random);

			for (LogicalOwnership candidate : order) {
				ArrayList <LogicalOwnership> reachable =
						reachableTargets(players, candidate, enemyCheckers);

				if (reachable.isEmpty()) continue;

				own = candidate;
				enemy = randomOf(reachable);
				break;
			}

			if (own != null) break;
		}

		if (own == null) {
			//nobody has a clear line: keep the preferred checker and take the closest enemy anyway
			own = randomOf(groups.get(0));
			enemy = closestTo(positionOf(own), enemyCheckers);

			Log.d(LOG_TAG, getComputerName() + ": no checker has a clear line; "
					+ own.entity.name + " attacks the closest enemy (" + enemy.entity.name + ");");
		}

		Position3 ownPlace = positionOf(own);
		Position3 enemyPlace = positionOf(enemy);

		attackDirect.set(enemyPlace, ownPlace);
		if (attackDirect.length3() <= 0) {
			Log.w(LOG_TAG, getComputerName() + ": " + own.entity.name + " and "
					+ enemy.entity.name + " share their position; no attack vector;");
			return false;
		}

		attackDirect.restore();
		attackDirect.selfMulti(power.value);
		attackDirect.commit(players, own.entity);

		attacksPlayed++;

		Log.i(LOG_TAG, getComputerName() + ": " + player.name.value + " attacks "
				+ own.entity.name + " -> " + enemy.entity.name
				+ " vector(" + attackDirect.getX() + ", " + attackDirect.getY() + ")"
				+ " power " + power.value + ";");

		return true;
	}

	private ArrayList <LogicalOwnership> controlledCheckers() {
		ArrayList <LogicalOwnership> candidates = new ArrayList <LogicalOwnership>();

		for (LogicalOwnership ownership : player.lstActiveOwnership) {
			if (ownership.isExist.value && ownership.isControlled.value) {
				candidates.add(ownership);
			}
		}

		return candidates;
	}

	/**
	 * Clusters of own checkers, largest first: a checker with a clear shot is taken from the biggest
	 * cluster when it has one, and only smaller clusters are tried when the bigger ones are blind.
	 * Clusters of the same size are in random order.
	 */
	private ArrayList <ArrayList <LogicalOwnership>> groupsByPreference(
			ArrayList <LogicalOwnership> ownCheckers) {

		ArrayList <ArrayList <LogicalOwnership>> groups = groupByProximity(ownCheckers);

		Collections.shuffle(groups, random);
		Collections.sort(groups, new Comparator <ArrayList <LogicalOwnership>>() {
			@Override
			public int compare(ArrayList <LogicalOwnership> first,
					ArrayList <LogicalOwnership> second) {
				return second.size() - first.size();
			}
		});

		return groups;
	}

	private ArrayList <LogicalOwnership> opponentCheckers(HandlerPlayers players) {
		ArrayList <LogicalOwnership> candidates = new ArrayList <LogicalOwnership>();

		for (LogicalPlayer opponent : players.lstPlayers) {
			if (opponent == player) continue;

			for (LogicalOwnership ownership : opponent.lstActiveOwnership) {
				if (ownership.isExist.value && ownership.entity != null) {
					candidates.add(ownership);
				}
			}
		}

		return candidates;
	}

	/** Target checkers with no other checker on the straight line from the shooter to them. */
	private ArrayList <LogicalOwnership> reachableTargets(HandlerPlayers players,
			LogicalOwnership shooter, ArrayList <LogicalOwnership> targets) {

		ArrayList <LogicalOwnership> reachable = new ArrayList <LogicalOwnership>();

		Position3 shooterPlace = positionOf(shooter);
		if (shooterPlace == null) return reachable;

		double shooterRadius = radiusOf(shooter);

		for (LogicalOwnership target : targets) {
			if (!isShotBlocked(players, shooter, target, shooterPlace, shooterRadius)) {
				reachable.add(target);
			}
		}

		return reachable;
	}

	/**
	 * Splits the controlled checkers into clusters of neighbours. Two checkers are close when their
	 * board cells are at most one column and one row apart, i.e. a king's move; a checker without a
	 * board cell forms a cluster of its own.
	 */
	private ArrayList <ArrayList <LogicalOwnership>> groupByProximity(
			ArrayList <LogicalOwnership> candidates) {

		int count = candidates.size();
		CellRef[] cells = new CellRef[count];

		for (int i = 0; i < count; i++) {
			cells[i] = nearestCell(positionOf(candidates.get(i)));
		}

		boolean[] visited = new boolean[count];
		ArrayList <ArrayList <LogicalOwnership>> groups = new ArrayList <ArrayList <LogicalOwnership>>();

		for (int start = 0; start < count; start++) {
			if (visited[start]) continue;

			ArrayList <LogicalOwnership> group = new ArrayList <LogicalOwnership>();
			ArrayList <Integer> open = new ArrayList <Integer>();

			open.add(start);
			visited[start] = true;

			while (!open.isEmpty()) {
				int at = open.remove(open.size() - 1);
				group.add(candidates.get(at));

				for (int other = 0; other < count; other++) {
					if (visited[other]) continue;
					if (!areNeighbours(cells[at], cells[other])) continue;

					visited[other] = true;
					open.add(other);
				}
			}

			groups.add(group);
		}

		return groups;
	}

	private boolean areNeighbours(CellRef first, CellRef second) {
		if (first == null || second == null) return false;
		if (first.grid != second.grid) return false;

		return Math.max(Math.abs(first.column - second.column),
				Math.abs(first.row - second.row)) <= 1;
	}

	/** Board cell nearest to the point, null when the map has no grid. */
	private CellRef nearestCell(Position3 position) {
		if (position == null) return null;

		EntityStorage storage = Engine.getEntityStorage();
		if (storage == null) return null;

		CellRef nearest = null;
		double nearestDistance = Double.MAX_VALUE;

		for (Entity entity : storage.lstEntities) {
			for (Component component : entity.lstComponents) {
				if (!(component instanceof LogicalGrid)) continue;

				LogicalGrid grid = (LogicalGrid) component;
				if (grid.cells == null || grid.columnsNumber.value <= 0 || grid.rowsNumber.value <= 0) {
					continue;
				}

				for (int c = 0; c < grid.cells.length; c++) {
					if (grid.cells[c] == null) continue;

					int rows = Math.min(grid.rowsNumber.value, grid.cells[c].length);
					for (int r = 0; r < rows; r++) {
						CellGrid cell = grid.cells[c][r];
						if (cell == null) continue;

						double dx = cell.position.getX() - position.x.value;
						double dy = cell.position.getY() - position.y.value;
						double distance = dx * dx + dy * dy;

						if (distance < nearestDistance) {
							nearestDistance = distance;
							nearest = new CellRef(grid, cell);
						}
					}
				}
			}
		}

		return nearest;
	}

	private static final class CellRef {

		final LogicalGrid grid;
		final int column;
		final int row;

		CellRef(LogicalGrid grid, CellGrid cell) {
			this.grid = grid;
			this.column = cell.column;
			this.row = cell.row;
		}
	}

	/** True when another active checker stands on the straight line from the shooter to the target. */
	private boolean isShotBlocked(HandlerPlayers players, LogicalOwnership shooter,
			LogicalOwnership target, Position3 from, double shooterRadius) {

		Position3 to = positionOf(target);
		if (to == null) return false;

		for (LogicalPlayer owner : players.lstPlayers) {
			for (LogicalOwnership other : owner.lstActiveOwnership) {
				if (other == shooter || other == target) continue;
				if (!other.isExist.value) continue;

				Position3 obstacle = positionOf(other);
				if (obstacle == null) continue;

				double clearance = shooterRadius + radiusOf(other);
				if (isSegmentNear(from, to, obstacle, clearance)) return true;
			}
		}

		return false;
	}

	/** True when the point is no further than {@code clearance} from the A-B segment. */
	private boolean isSegmentNear(Position3 from, Position3 to, Position3 point, double clearance) {
		double dx = to.getX() - from.getX();
		double dy = to.getY() - from.getY();
		double lengthSquared = dx * dx + dy * dy;

		if (lengthSquared <= 0) return false;

		double t = ((point.getX() - from.getX()) * dx
				+ (point.getY() - from.getY()) * dy) / lengthSquared;
		t = Math.max(0, Math.min(1, t));

		double closestX = from.getX() + t * dx;
		double closestY = from.getY() + t * dy;
		double offX = point.getX() - closestX;
		double offY = point.getY() - closestY;

		return offX * offX + offY * offY <= clearance * clearance;
	}

	private LogicalOwnership closestTo(Position3 from, ArrayList <LogicalOwnership> candidates) {
		LogicalOwnership closest = null;
		double closestDistance = Double.MAX_VALUE;

		for (LogicalOwnership candidate : candidates) {
			Position3 place = positionOf(candidate);
			if (place == null) continue;

			double dx = place.getX() - from.getX();
			double dy = place.getY() - from.getY();
			double distance = dx * dx + dy * dy;

			if (distance < closestDistance) {
				closestDistance = distance;
				closest = candidate;
			}
		}

		return closest == null ? randomOf(candidates) : closest;
	}

	/** Radius of the checker's physical circle, 0 when the entity has no circle. */
	private double radiusOf(LogicalOwnership ownership) {
		if (ownership.entity == null) return 0;

		for (Component component : ownership.entity.lstComponents) {
			if (component instanceof PhysicalCircle) {
				return ((PhysicalCircle) component).radius.value;
			}
		}

		return 0;
	}

	private LogicalOwnership randomOf(ArrayList <LogicalOwnership> candidates) {
		if (candidates.isEmpty()) return null;
		return candidates.get(random.nextInt(candidates.size()));
	}

	/** The physical position while the checker has a shape, the logical one otherwise. */
	private Position3 positionOf(LogicalOwnership ownership) {
		if (ownership.entity != null) {
			for (PhysicalInterface physical : ownership.entity.lstPhysicals) {
				return physical.position;
			}

			for (Component component : ownership.entity.lstComponents) {
				return component.position;
			}
		}

		return ownership.position;
	}

	private String getComputerName() {
		return playerName.value.length() == 0 ? "computer" : "computer " + playerName.value;
	}
}
