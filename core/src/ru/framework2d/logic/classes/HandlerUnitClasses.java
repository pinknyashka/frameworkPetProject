package ru.framework2d.logic.classes;

import java.util.ArrayList;

import ru.framework2d.core.Component;
import ru.framework2d.core.ComponentsHandler;
import ru.framework2d.core.DataContext;
import ru.framework2d.core.Entity;
import ru.framework2d.core.EntityStorage;
import ru.framework2d.data.Bool;
import ru.framework2d.data.DataInterface;
import ru.framework2d.data.Position3;
import ru.framework2d.compat.Log;
import ru.framework2d.logic.fields.LogicalField;
import ru.framework2d.logic.fields.LogicalUnit;
import ru.framework2d.logic.grids.CellGrid;
import ru.framework2d.logic.grids.LogicalGrid;
import ru.framework2d.logic.players.HandlerPlayers;
import ru.framework2d.physics.collisions.PhysicalShape;
import ru.framework2d.logic.players.LogicalOwnership;
import ru.framework2d.logic.players.LogicalPlayer;
import ru.framework2d.logic.turns.TurnRules;

public class HandlerUnitClasses extends ComponentsHandler implements TurnRules {

	private static final String LOG_TAG = "Logical";

	public final ArrayList <UnitClass> lstUnitClasses = new ArrayList <UnitClass>();

	public UnitClass lastActedUnit = null;
	public String actionOwnerName = "";
	public boolean actionOpen = false;
	private boolean roundResetPending = false;

	/**
	 * Desk exits of the acting player's own checkers during the open action. Any of them is "the
	 * mistake": the turn always passes to the next player, whatever class bonus the attack earned.
	 */
	private int ownerExitsThisAction = 0;
	private String ownerExitUnitName = "";

	public final ArrayList <UnitClass> activationCandidates = new ArrayList <UnitClass>();
	private final ArrayList <UnitClass> delayedReturns = new ArrayList <UnitClass>();
	private HandlerPlayers playersHandler = null;

	/** Scratch place used to ask a field whether an arbitrary point lies on it. */
	private final Position3 placeProbe = new Position3();

	@SuppressWarnings("unchecked")
	public HandlerUnitClasses() {
		super(3,
				(Class <Component>) Infantry.class.asSubclass(Component.class),
				(Class <Component>) Cavalry.class.asSubclass(Component.class),
				(Class <Component>) Minigun.class.asSubclass(Component.class));

		getContexts();
		loadEntities(entityStorage);
		installInPlayersHandler();
	}

	@Override
	public void setOptions(ru.framework2d.core.TagOptions options) {
		// phase 2 keeps the map wiring simple; optional per-handler tuning belongs to later phases
	}

	@Override
	public boolean startWork(int delay) {
		return false;
	}

	@Override
	public Component connectComponent(Component component) {
		super.connectComponent(component);

		if (component instanceof UnitClass && component.entity != null) {
			UnitClass unit = (UnitClass) component;

			if (!component.entity.isPrototype && !lstUnitClasses.contains(unit)) {
				lstUnitClasses.add(unit);
			}
		}

		return component;
	}

	@Override
	public boolean transferData(Entity object, DataInterface data) {
		if (object == null || data == null) return false;

		DataContext context = data.getContext();
		if (context == null) return false;

		UnitClass unit = findClass(object);
		if (unit == null) return false;

		if (context == unit.actionStarted.getContext()) {
			Log.i(LOG_TAG, name + ": class action signal <" + context.name + "> in " + object.name);
			startAction(unit);
			return true;
		}

		if (context == unit.wasAttacked.getContext()) {
			Log.i(LOG_TAG, name + ": class attack signal <" + context.name + "> in " + object.name);
			recordAttack(unit);
			return true;
		}

		if (data instanceof Bool && context == unit.remainsOnBoard.getContext()) {
			Log.i(LOG_TAG, name + ": class exist signal <" + context.name + "> in " + object.name
					+ ": " + ((Bool) data).value);
			handleExistence(unit, ((Bool) data).value);
			return true;
		}

		return false;
	}

	@Override
	public LogicalPlayer keepTurnPlayer(LogicalPlayer justActed, ArrayList <LogicalPlayer> players) {
		activationCandidates.clear();

		if (justActed == null || !actionOpen || lastActedUnit == null) return null;

		UnitClass acting = lastActedUnit;
		if (!belongsTo(acting, justActed.name.value)) return null;

		//the loss penalty comes before every class bonus: losing any of his own checkers during
		//the action ends the turn, even when the attack itself qualified for a follow-up move
		if (ownerExitsThisAction > 0) {
			Log.i(LOG_TAG, name + ": turn: " + justActed.name.value + " penalty, own checker "
					+ ownerExitUnitName + " left the desk during the action (exits "
					+ ownerExitsThisAction + "); turn passes;");
			return null;
		}

		if (acting instanceof Cavalry) return keepCavalryTurn(acting, justActed);
		if (acting instanceof Minigun) return keepMinigunTurn(acting, justActed);
		return keepKillBasedTurn(acting, justActed);
	}

	@Override
	public void onRoundFinished(LogicalPlayer player) {
		processDelayedReturns();
		roundResetPending = true;

		for (UnitClass unit : lstUnitClasses) {
			stopMovement(unit.entity);
			unit.resetCombatDamage();
			unit.resetMovementStats();
			unit.didAttack.value = false;
			unit.enemiesDestroyed.value = 0;
			unit.clearActivationCandidates();
			unit.lastKnownOnBoard = unit.remainsOnBoard.value;
		}

		activationCandidates.clear();
		actionOpen = false;
		lastActedUnit = null;
		actionOwnerName = "";
		ownerExitsThisAction = 0;
		ownerExitUnitName = "";

		Log.i(LOG_TAG, name + ": class combat state reset after round end"
				+ (player == null ? "" : " for " + player.name.value)
				+ "; eligibility reset for " + lstUnitClasses.size() + " unit(s);");
	}

	@Override
	public void movementStopped(LogicalPlayer player) {
		processDelayedReturns();
		//the desk is at rest here, and the next action is what can hit somebody: record where every
		//checker stands now so that a survivable exit returns it to this place
		refreshReturnSpots();
	}

	@Override
	public void onTurnStarted(LogicalPlayer player) {
		//the player is about to take a new action, so this is the last moment before the desk can be
		//hit again; every unit is snapshotted, not only the units of the player who got the turn
		refreshReturnSpots();

		boolean resetRound = roundResetPending;
		boolean gated = !resetRound && !activationCandidates.isEmpty();
		UnitClass acting = lastActedUnit;

		int eligibleCount = 0;
		int controlledCount = 0;
		int activeCount = 0;

		if (player != null) {
			for (UnitClass unit : lstUnitClasses) {
				if (!belongsTo(unit, player.name.value)) continue;

				boolean activeUnit = !unit.destroyed && unit.remainsOnBoard.value;
				if (activeUnit) activeCount++;

				if (resetRound) {
					if (activeUnit) {
						unit.lastKnownOnBoard = true;
						updateCurrentCell(unit);
						updateReturnSpot(unit);
						unit.resetMovementStats();
						unit.eligibleToAct = true;
						setControlled(unit, true);
					} 
					else {
						unit.lastKnownOnBoard = false;
						unit.eligibleToAct = true;
						unit.hasActedThisTurn = false;
						setControlled(unit, false);
					}
				} 
				else if (gated) {
					boolean candidate = activeUnit && activationCandidates.contains(unit);
					unit.eligibleToAct = candidate;
					unit.hasActedThisTurn = unit == acting || !activeUnit;

					if (candidate) {
						updateReturnSpot(unit);
						setControlled(unit, true);
					} 
					else {
						setControlled(unit, false);
					}
				} 
				else if (activeUnit) {
					unit.resetMovementStats();
					updateReturnSpot(unit);
					unit.eligibleToAct = true;
					setControlled(unit, true);
				}
				else {
					unit.eligibleToAct = false;
					unit.hasActedThisTurn = true;
					setControlled(unit, false);
				}

				if (unit.eligibleToAct) eligibleCount++;
				if (isControlled(unit)) controlledCount++;
			}
		}

		Log.i(LOG_TAG, name + ": turn start: " + (player == null ? "?" : player.name.value)
				+ " gated=" + gated
				+ " roundReset=" + resetRound
				+ " active=" + activeCount
				+ " eligible=" + eligibleCount
				+ " controlled=" + controlledCount
				+ " candidates=" + activationCandidates.size()
				+ " lastActed=" + (acting == null ? "none" : acting.entity.name) + ";");

		roundResetPending = false;
		activationCandidates.clear();
		actionOpen = false;
		lastActedUnit = null;
		actionOwnerName = "";
		ownerExitsThisAction = 0;
		ownerExitUnitName = "";
	}

	@Override
	public String rulesName() {
		return "class-abilities";
	}

	private LogicalPlayer keepKillBasedTurn(UnitClass acting, LogicalPlayer justActed) {
		if (acting.killsForBonusTurn.value <= 0) return null;
		if (acting.destroyed || !acting.remainsOnBoard.value) {
			Log.i(LOG_TAG, name + ": turn: " + justActed.name.value + " bonus is not kept for "
					+ acting.entity.name + " (unit is off board after "
					+ acting.enemiesDestroyed.value + " kill(s));");
			return null;
		}
		if (acting.enemiesDestroyed.value < acting.killsForBonusTurn.value) {
			Log.i(LOG_TAG, name + ": turn: " + justActed.name.value + " bonus is not kept for "
					+ acting.entity.name + " (kills " + acting.enemiesDestroyed.value + "/"
					+ acting.killsForBonusTurn.value + ");");
			return null;
		}

		acting.clearActivationCandidates();
		updateCurrentCell(acting);

		Log.i(LOG_TAG, name + ": turn: checking kill rule for " + acting.entity.name
				+ " owner " + justActed.name.value
				+ " kills " + acting.enemiesDestroyed.value + "/" + acting.killsForBonusTurn.value
				+ " currentCell (" + acting.cellColumn + ", " + acting.cellRow + ")"
				+ " startCell (" + acting.actionStartColumn + ", " + acting.actionStartRow + ")"
				+ " range " + acting.adjacencyRange.value + ";");

		for (UnitClass candidate : lstUnitClasses) {
			if (candidate == acting) continue;
			if (!belongsTo(candidate, justActed.name.value)) continue;
			if (candidate.hasActedThisTurn) {
				Log.i(LOG_TAG, name + ": candidate skipped: " + candidate.entity.name
						+ " already acted this turn;");
				continue;
			}
			if (candidate.destroyed || !candidate.remainsOnBoard.value) {
				Log.i(LOG_TAG, name + ": candidate skipped: " + candidate.entity.name
						+ " is not active (destroyed=" + candidate.destroyed
						+ ", onBoard=" + candidate.remainsOnBoard.value + ");");
				continue;
			}

			updateCurrentCell(candidate);

			if (acting.adjacencyRange.value <= 0) continue;

			int distance = chebyshevDistance(candidate.cellColumn, candidate.cellRow,
					acting.actionStartColumn, acting.actionStartRow);
			boolean inside = distance <= acting.adjacencyRange.value;

			if (inside) {
				activationCandidates.add(candidate);
				acting.activationCandidates.add(candidate);
			}

			Log.i(LOG_TAG, name + ": candidate: " + candidate.entity.name
					+ " cell (" + candidate.cellColumn + ", " + candidate.cellRow + ")"
					+ " pos=(" + candidate.position.x.value + ", " + candidate.position.y.value + ")"
					+ " distance " + distance + "/" + acting.adjacencyRange.value
					+ " accepted=" + inside + ";");
		}

		if (acting.adjacencyRange.value > 0 && activationCandidates.isEmpty()) {
			Log.i(LOG_TAG, name + ": turn: " + justActed.name.value + " bonus is not kept for "
					+ acting.entity.name + " (no adjacent candidates after "
					+ acting.enemiesDestroyed.value + " kill(s));");
			return null;
		}

		logKeep(justActed, acting);
		return justActed;
	}

	private LogicalPlayer keepMinigunTurn(UnitClass acting, LogicalPlayer justActed) {
		if (acting.destroyed || !acting.remainsOnBoard.value) return null;
		if (acting.killsForBonusTurn.value <= 0) return null;
		if (acting.enemiesDestroyed.value < acting.killsForBonusTurn.value) return null;

		acting.clearActivationCandidates();
		activationCandidates.clear();
		logKeep(justActed, acting);
		return justActed;
	}

	private LogicalPlayer keepCavalryTurn(UnitClass acting, LogicalPlayer justActed) {
		if (acting.destroyed || !acting.remainsOnBoard.value) return null;

		acting.clearActivationCandidates();
		updateCurrentCell(acting);

		boolean engaged = acting.contactedThisAction || acting.enemiesDestroyed.value > 0;

		if (acting.movementOnlyNextAction) {
			acting.movementOnlyNextAction = false;

			if (engaged) {
				Log.i(LOG_TAG, name + ": turn: " + justActed.name.value + " cavalry bonus movement failed"
						+ " (contacted during movement-only action);");
				return null;
			}

			activationCandidates.add(acting);
			acting.activationCandidates.add(acting);
			Log.i(LOG_TAG, name + ": turn: " + justActed.name.value + " keeps the turn with cavalry "
					+ acting.entity.name + " after movement-only follow-up;");
			return justActed;
		}

		if (!engaged) {
			activationCandidates.add(acting);
			acting.activationCandidates.add(acting);
			Log.i(LOG_TAG, name + ": turn: " + justActed.name.value + " keeps the turn with cavalry "
					+ acting.entity.name + " after a move without contact;");
			return justActed;
		}

		if (acting.killsForBonusTurn.value > 0
				&& acting.enemiesDestroyed.value >= acting.killsForBonusTurn.value) {
			acting.movementOnlyNextAction = true;
			activationCandidates.add(acting);
			acting.activationCandidates.add(acting);
			Log.i(LOG_TAG, name + ": turn: " + justActed.name.value + " keeps the turn with cavalry "
					+ acting.entity.name + " (kills " + acting.enemiesDestroyed.value
					+ ", next action is movement-only);");
			return justActed;
		}

		return null;
	}

	private void logKeep(LogicalPlayer player, UnitClass acting) {
		Log.i(LOG_TAG, name + ": turn: " + player.name.value + " keeps the turn with "
				+ acting.entity.name + " (class " + acting.getShortClassName()
				+ ", kills " + acting.enemiesDestroyed.value
				+ ", candidates " + activationCandidates.size() + ");");
	}

	private void installInPlayersHandler() {
		if (enginesManager == null) return;

		for (ComponentsHandler handler : enginesManager.lstHandlers) {
			if (handler instanceof HandlerPlayers) {
				installInto((HandlerPlayers) handler);
				return;
			}
		}

		Log.w(LOG_TAG, name + ": no HandlerPlayers in this map; class turn rules are not installed;");
	}

	void installInto(HandlerPlayers players) {
		if (players == null) return;

		playersHandler = players;

		if (players.turnRules == null
				|| players.turnRules.rulesName().contentEquals("sequential")) {
			players.turnRules = this;
			Log.i(LOG_TAG, name + ": class turn rules installed into " + players.name + ";");
		} 
		else {
			Log.w(LOG_TAG, name + ": HandlerPlayers already uses rule <"
					+ players.turnRules.rulesName() + ">; class rules not installed;");
		}
	}

	UnitClass findClass(Entity object) {
		if (object == null) return null;

		for (ru.framework2d.logic.LogicalInterface logical : object.lstLogicals) {
			if (logical instanceof UnitClass) return (UnitClass) logical;
		}

		return null;
	}

	private boolean startAction(UnitClass unit) {
		if (!unit.remainsOnBoard.value || unit.destroyed) {
			Log.w(LOG_TAG, name + ": class action refused: " + unit.entity.name
					+ " is not an active unit on the board;");
			return false;
		}

		roundResetPending = false;
		actionOpen = true;
		lastActedUnit = unit;
		actionOwnerName = ownerNameOf(unit);

		openOwnersTurnAction(unit);

		for (UnitClass other : lstUnitClasses) {
			other.exitProcessedThisAction = false;
		}

		ownerExitsThisAction = 0;
		ownerExitUnitName = "";

		updateCurrentCell(unit);
		updateReturnSpot(unit);
		unit.actionStartColumn = unit.cellColumn;
		unit.actionStartRow = unit.cellRow;
		unit.hasActedThisTurn = true;
		unit.eligibleToAct = false;
		unit.didAttack.value = true;
		unit.contactedThisAction = false;
		unit.enemiesDestroyed.value = 0;
		unit.remainsOnBoard.value = true;
		unit.lastKnownOnBoard = true;
		unit.clearActivationCandidates();

		String suffix = unit.movementOnlyNextAction ? " (movement-only follow-up)" : "";
		Log.i(LOG_TAG, name + ": class action started: " + unit.entity.name + " owner " + actionOwnerName
				+ " cell (" + unit.actionStartColumn + ", " + unit.actionStartRow + ")"
				+ " pos=(" + unit.position.x.value + ", " + unit.position.y.value + ")"
				+ suffix + ";");
		return true;
	}

	/**
	 * The shot is the action: the acting player's turn is opened here, so the turn closes when the
	 * board settles whatever the touch layer reports afterwards and even when no checker leaves the
	 * battlefield.
	 */
	private void openOwnersTurnAction(UnitClass unit) {
		if (playersHandler == null) {
			Log.w(LOG_TAG, name + ": turn: no HandlerPlayers in this map; the action of "
					+ unit.entity.name + " cannot open a turn;");
			return;
		}

		LogicalOwnership ownership = ownershipOf(unit.entity);
		if (ownership == null || ownership.owner == null) {
			Log.w(LOG_TAG, name + ": turn: " + unit.entity.name
					+ " has no resolved owner; the action cannot open a turn;");
			return;
		}

		playersHandler.openTurnAction(ownership.owner);
	}

	private void recordAttack(UnitClass unit) {
		unit.contactedThisAction = true;
		unit.didAttack.value = true;
	}

	private void handleExistence(UnitClass unit, boolean exists) {
		if (exists) {
			handleBoarding(unit);
			return;
		}

		handleDeskExit(unit);
	}

	private void handleBoarding(UnitClass unit) {
		unit.remainsOnBoard.value = true;
		unit.lastKnownOnBoard = true;
		unit.exitProcessedThisAction = false;

		syncOwnershipExist(unit, true);
		updateCurrentCell(unit);
		updateReturnSpot(unit);

		if (shouldControlActiveUnit(unit)) {
			setControlled(unit, true);
		}
	}

	private void handleDeskExit(UnitClass unit) {
		if (!unit.lastKnownOnBoard) {
			Log.i(LOG_TAG, name + ": class exit ignored: " + unit.entity.name
					+ " is already known off board;");
			return;
		}

		boolean alreadyProcessed = unit.exitProcessedThisAction;

		rememberExitPoint(unit);

		unit.remainsOnBoard.value = false;
		unit.lastKnownOnBoard = false;
		stopMovement(unit.entity);

		Log.i(LOG_TAG, name + ": class exit: " + unit.entity.name
				+ " owner=" + ownerNameOf(unit)
				+ " durability=" + unit.durabilitySpent + "/" + unit.hitsToDestroy.value
				+ " duplicate=" + alreadyProcessed
				+ " lastActed=" + (lastActedUnit == null ? "none" : lastActedUnit.entity.name) + ";");

		if (alreadyProcessed) return;

		unit.exitProcessedThisAction = true;

		if (chargesOffWithoutContact(unit)) {
			//the cavalry carried itself past the boundary before engaging anybody, so the checker is not
			//lost: it spends no durability, is not counted as a knock for the opponent, does not end the
			//turn of its owner, and comes back where it left instead of where it stood before the action
			unit.returnsToExitPoint = true;
			queueDelayedReturn(unit);

			Log.i(LOG_TAG, name + ": class exit is a cavalry charge without contact: " + unit.entity.name
					+ " comes back at the exit point (" + unit.exitX + ", " + unit.exitY + ");");
			return;
		}

		unit.returnsToExitPoint = false;
		recordEnemyDeskExit(unit);
		spendDurability(unit);
		recordOwnerDeskExitPenalty(unit);

		if (canReturnToDesk(unit)) {
			queueDelayedReturn(unit);
			return;
		}

		removeUnitFromDesk(unit);
	}

	/**
	 * Cavalry only: an exit of a cavalry that engaged nobody since it last acted is a charge that
	 * overshot the desk, not a loss.
	 *
	 * The same "engaged" test {@link #keepCavalryTurn} uses. A collision commits the contact signal on
	 * both bodies, so a cavalry knocked off by an enemy has engaged and is handled as any other loss.
	 */
	private boolean chargesOffWithoutContact(UnitClass unit) {
		if (!(unit instanceof Cavalry)) return false;
		return !unit.contactedThisAction && unit.enemiesDestroyed.value <= 0;
	}

	/** Where the unit was when the field reported the escape, kept for a return at the exit point. */
	private void rememberExitPoint(UnitClass unit) {
		if (unit == null) return;

		unit.exitX = unit.position.x.value;
		unit.exitY = unit.position.y.value;
		unit.exitAlpha = unit.position.getAlpha();
		unit.hasExitPosition = true;
	}

	private void spendDurability(UnitClass unit) {
		if (unit.hitsToDestroy.value > 0 && unit.durabilitySpent < unit.hitsToDestroy.value) {
			unit.durabilitySpent++;
		}
	}

	private boolean canReturnToDesk(UnitClass unit) {
		return unit.hitsToDestroy.value > 0 && unit.durabilitySpent < unit.hitsToDestroy.value;
	}

	private void queueDelayedReturn(UnitClass unit) {
		if (!delayedReturns.contains(unit)) delayedReturns.add(unit);

		unit.destroyed = false;
		syncOwnershipExist(unit, false);
		markLogicalUnitOnBoard(unit, false);
		setControlled(unit, false);

		Log.i(LOG_TAG, name + ": class exit delayed return queued: " + unit.entity.name
				+ " durability " + unit.durabilitySpent + "/" + unit.hitsToDestroy.value
				+ "; pending returns=" + delayedReturns.size() + ";");
	}

	private void processDelayedReturns() {
		if (delayedReturns.isEmpty()) return;

		refreshCurrentCellsForBoardedUnits();

		ArrayList <UnitClass> returning = new ArrayList <UnitClass>(delayedReturns);
		delayedReturns.clear();

		for (UnitClass unit : returning) {
			if (unit == null || unit.destroyed) continue;
			returnUnitToDesk(unit);
		}
	}

	private void refreshCurrentCellsForBoardedUnits() {
		for (UnitClass unit : lstUnitClasses) {
			if (unit == null || unit.destroyed || !unit.lastKnownOnBoard) continue;
			updateCurrentCell(unit);
		}
	}

	private void returnUnitToDesk(UnitClass unit) {
		boolean atExitPoint = unit.returnsToExitPoint;

		CellGrid returnedCell = restoreUnitPosition(unit, atExitPoint);
		unit.returnsToExitPoint = false;

		unit.remainsOnBoard.value = true;
		unit.lastKnownOnBoard = true;
		unit.destroyed = false;
		unit.exitProcessedThisAction = false;

		syncOwnershipExist(unit, true);
		markLogicalUnitOnBoard(unit, true);
		unit.remainsOnBoard.commit(this, unit.entity);

		updateCurrentCell(unit);
		updateReturnSpot(unit);

		if (shouldControlActiveUnit(unit)) {
			setControlled(unit, true);
		}

		Log.i(LOG_TAG, name + ": class unit returned to the desk: " + unit.entity.name
				+ " to " + returnPlacement(atExitPoint, returnedCell)
				+ " pos=(" + unit.position.x.value + ", " + unit.position.y.value + ")"
				+ " durability " + unit.durabilitySpent + "/" + unit.hitsToDestroy.value + ";");
	}

	private String returnPlacement(boolean atExitPoint, CellGrid cell) {
		if (cell != null) return "cell (" + cell.column + ", " + cell.row + ")";
		if (atExitPoint) return "the free spot at its exit point";
		return "its saved spot";
	}

	private void removeUnitFromDesk(UnitClass unit) {
		unit.remainsOnBoard.value = false;
		unit.lastKnownOnBoard = false;
		unit.destroyed = true;
		unit.hasReturnPosition = false;

		markLogicalUnitOnBoard(unit, false);
		setControlled(unit, false);
		syncOwnershipExist(unit, false);
	}

	private void recordEnemyDeskExit(UnitClass unit) {
		if (!actionOpen || lastActedUnit == null) {
			Log.i(LOG_TAG, name + ": class exit not counted: " + unit.entity.name
					+ " because no class action is open;");
			return;
		}

		if (unit == lastActedUnit) {
			Log.i(LOG_TAG, name + ": class exit not counted: " + unit.entity.name
					+ " is the last acted unit;");
			return;
		}

		String exitedOwner = ownerNameOf(unit);
		if (exitedOwner.length() == 0) {
			Log.w(LOG_TAG, name + ": class exit not counted: " + unit.entity.name
					+ " has no owner;");
			return;
		}

		if (exitedOwner.contentEquals(actionOwnerName)) {
			Log.i(LOG_TAG, name + ": class exit not counted: " + unit.entity.name
					+ " belongs to action owner " + actionOwnerName + ";");
			return;
		}

		lastActedUnit.enemiesDestroyed.value++;
		Log.i(LOG_TAG, name + ": class enemy knocked off the desk: " + unit.entity.name
				+ " durability " + unit.durabilitySpent + "/" + unit.hitsToDestroy.value
				+ "; knock counted for " + lastActedUnit.entity.name + ";");
	}

	/**
	 * Marks the acting player's own desk exit as the mistake that ends his turn. Every exit counts,
	 * including a survivable one that returns to the desk later: leaving the battlefield is what the
	 * player is penalised for, not only losing the checker for good.
	 */
	private void recordOwnerDeskExitPenalty(UnitClass unit) {
		if (!actionOpen || lastActedUnit == null) {
			Log.d(LOG_TAG, name + ": class exit penalty skipped: " + unit.entity.name
					+ " left the desk outside an action;");
			return;
		}

		String exitedOwner = ownerNameOf(unit);
		if (exitedOwner.length() == 0) return;
		if (!exitedOwner.contentEquals(actionOwnerName)) return;

		ownerExitsThisAction++;
		ownerExitUnitName = unit.entity.name;

		Log.i(LOG_TAG, name + ": class exit penalty: " + unit.entity.name
				+ " belongs to action owner " + actionOwnerName
				+ " durability=" + unit.durabilitySpent + "/" + unit.hitsToDestroy.value
				+ " own exits this action=" + ownerExitsThisAction + ";");
	}

	/**
	 * Snapshots where every unit that is on the desk stands right now.
	 *
	 * A survivable desk exit restores a unit to the position saved by {@link #updateReturnSpot}, and
	 * a unit is moved not only by its own action but also by every checker that hits it. So the
	 * snapshot has to follow the unit: without a refresh at desk-at-rest moments a checker that was
	 * pushed over the desk during the turns of the opponent returns to the cell it occupied when it
	 * performed its own last action, several turns earlier.
	 *
	 * Both call sites of this method are desk-at-rest moments - the field has reported that nothing
	 * moves any more, and a new action is about to start - so the saved position is the place the
	 * unit occupied immediately before the next hit. A unit that has already left the desk and waits
	 * for its delayed return is skipped by {@link #updateReturnSpot} and keeps the position it had
	 * before the exit.
	 */
	private void refreshReturnSpots() {
		for (UnitClass unit : lstUnitClasses) {
			updateReturnSpot(unit);
		}
	}

	private void updateReturnSpot(UnitClass unit) {
		if (unit == null || unit.destroyed || !unit.lastKnownOnBoard) return;

		updateCurrentCell(unit);

		unit.returnX = unit.position.x.value;
		unit.returnY = unit.position.y.value;
		unit.returnAlpha = unit.position.getAlpha();
		unit.hasReturnPosition = true;
	}

	private CellGrid restoreUnitPosition(UnitClass unit) {
		return restoreUnitPosition(unit, false);
	}

	/**
	 * Puts a unit that comes back to the desk at its target point.
	 *
	 * The unit is snapped to the nearest free cell of the desk, which is what a Minigun returning to
	 * the place it held before the hit uses. A cavalry that comes back at the place it left the desk
	 * at is placed at that place itself when nothing is in the way there, and only moves to the
	 * nearest free cell when the exact spot is taken or lies outside the field.
	 *
	 * @return the cell the unit was snapped to, or null when it was placed at the target point
	 */
	private CellGrid restoreUnitPosition(UnitClass unit, boolean atExitPoint) {
		if (unit == null || unit.entity == null) return null;

		double targetX;
		double targetY;
		double targetAlpha;

		if (atExitPoint && unit.hasExitPosition) {
			//the field reports the escape after the boundary is already crossed, so the exit point is
			//pulled back inside the field before it is used as a target
			double[] inside = pullInsideKnownFields(logicalUnitOf(unit), unit.exitX, unit.exitY);

			targetX = inside[0];
			targetY = inside[1];
			targetAlpha = unit.exitAlpha;
		} 
		else {
			targetX = unit.hasReturnPosition ? unit.returnX : unit.position.x.value;
			targetY = unit.hasReturnPosition ? unit.returnY : unit.position.y.value;
			targetAlpha = unit.hasReturnPosition ? unit.returnAlpha : unit.position.getAlpha();
		}

		CellGrid cell = null;

		if (!atExitPoint || !isPositionFree(unit, targetX, targetY)) {
			cell = findNearestFreeCell(unit, targetX, targetY);

			if (cell != null) {
				targetX = cell.position.getX();
				targetY = cell.position.getY();
			}
		}

		unit.position.x.value = targetX;
		unit.position.y.value = targetY;
		unit.position.setAlpha(targetAlpha);
		applyPositionToEntity(unit.entity, targetX, targetY, targetAlpha);
		refreshPhysicalOccupiedAreas(unit.entity);
		unit.position.commit(this, unit.entity);

		return cell;
	}

	private void applyPositionToEntity(Entity object, double x, double y, double alpha) {
		if (object == null) return;

		for (Component component : object.lstComponents) {
			component.position.x.value = x;
			component.position.y.value = y;
			component.position.setAlpha(alpha);
		}
	}

	private void refreshPhysicalOccupiedAreas(Entity object) {
		if (object == null) return;

		for (ru.framework2d.physics.PhysicalInterface physical : object.lstPhysicals) {
			if (physical instanceof PhysicalShape) {
				((PhysicalShape) physical).occupiedArea.validateAabb();
			}
		}
	}

	private CellGrid findNearestFreeCell(UnitClass unit, double x, double y) {
		EntityStorage storage = getEntityStorage();
		if (storage == null) return null;

		CellGrid bestCell = null;
		double bestDistance = Double.MAX_VALUE;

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
						if (cell == null || isCellOccupied(unit, cell)) continue;

						double dx = cell.position.getX() - x;
						double dy = cell.position.getY() - y;
						double distance = dx * dx + dy * dy;

						if (distance < bestDistance) {
							bestDistance = distance;
							bestCell = cell;
						}
					}
				}
			}
		}

		return bestCell;
	}

	private boolean isCellOccupied(UnitClass unit, CellGrid cell) {
		if (cell == null) return false;

		double halfWidth = cell.width > 0 ? cell.width / 2.0 : 0;
		double halfHeight = cell.height > 0 ? cell.height / 2.0 : 0;

		if (overlapsAnotherUnit(unit, cell.position.getX(), cell.position.getY(),
				Math.min(halfWidth, halfHeight))) {
			return true;
		}

		for (UnitClass other : lstUnitClasses) {
			if (other == unit || other.destroyed) continue;
			if (!other.lastKnownOnBoard && !other.remainsOnBoard.value) continue;

			if (other.lastKnownOnBoard) {
				if (other.cellColumn == cell.column && other.cellRow == cell.row) return true;

				if (halfWidth > 0 && halfHeight > 0
						&& Math.abs(cell.position.getX() - other.position.x.value) < halfWidth
						&& Math.abs(cell.position.getY() - other.position.y.value) < halfHeight) {
					return true;
				}
			}
		}

		return false;
	}

	/**
	 * True when a checker that is on the desk (or is waiting to return to it) covers the point.
	 *
	 * @param fallbackRadius the radius to assume for a unit without a physical shape, so that a map
	 *                       without shapes still keeps its checkers apart
	 */
	private boolean overlapsAnotherUnit(UnitClass unit, double x, double y, double fallbackRadius) {
		double returningRadius = physicalRadius(unit, fallbackRadius);

		for (UnitClass other : lstUnitClasses) {
			if (other == unit || other.destroyed) continue;
			if (!other.lastKnownOnBoard && !other.remainsOnBoard.value) continue;

			//a unit that is off the desk blocks the place it is on its way back to
			double otherX = other.hasReturnPosition && !other.lastKnownOnBoard
					? other.returnX : other.position.x.value;
			double otherY = other.hasReturnPosition && !other.lastKnownOnBoard
					? other.returnY : other.position.y.value;

			double limit = returningRadius + physicalRadius(other, fallbackRadius);
			double dx = x - otherX;
			double dy = y - otherY;

			if (limit > 0 && dx * dx + dy * dy < limit * limit) return true;
		}

		return false;
	}

	/**
	 * True when the point lies on every field the unit belongs to and no other checker covers it.
	 *
	 * The radius of a unit without a physical shape falls back to the half size of the nearest desk
	 * cell, which is the clearance the cell placement gives checkers in such a map.
	 */
	private boolean isPositionFree(UnitClass unit, double x, double y) {
		if (!isInsideKnownFields(logicalUnitOf(unit), x, y)) return false;
		return !overlapsAnotherUnit(unit, x, y, nearestCellHalfSize(x, y));
	}

	/** Half of the smaller side of the desk cell nearest to the point, 0 when the map has no grid. */
	private double nearestCellHalfSize(double x, double y) {
		CellGrid cell = nearestCell(x, y);
		if (cell == null) return 0;

		double halfWidth = cell.width > 0 ? cell.width / 2.0 : 0;
		double halfHeight = cell.height > 0 ? cell.height / 2.0 : 0;

		return Math.min(halfWidth, halfHeight);
	}

	/**
	 * Moves the point inside every field of the unit that rejects it, by walking from the point
	 * towards the centre of that field.
	 *
	 * An exit sample is only slightly past the boundary, so the walk starts with short steps and
	 * reaches the centre of the field only for a point that lies far outside it.
	 */
	private double[] pullInsideKnownFields(LogicalUnit logicalUnit, double x, double y) {
		if (logicalUnit == null) return new double[] { x, y };

		for (LogicalField field : logicalUnit.lstFieldsToCheck) {
			if (field == null || !field.isEnabled.value) continue;
			if (isInsideKnownFields(logicalUnit, x, y)) continue;

			double centreX = field.position.x.value;
			double centreY = field.position.y.value;

			for (int step = 1; step <= 20; step++) {
				double insideX = x + (centreX - x) * step / 20.0;
				double insideY = y + (centreY - y) * step / 20.0;

				if (!isInsideKnownFields(logicalUnit, insideX, insideY)) continue;

				x = insideX;
				y = insideY;
				break;
			}
		}

		return new double[] { x, y };
	}

	private double physicalRadius(UnitClass unit, double fallbackRadius) {
		if (unit == null || unit.entity == null) return fallbackRadius;

		for (ru.framework2d.physics.PhysicalInterface physical : unit.entity.lstPhysicals) {
			if (physical instanceof PhysicalShape) {
				double radius = ((PhysicalShape) physical).occupiedArea.radius;
				if (radius > 0) return radius;
			}
		}

		return fallbackRadius;
	}

	private void stopMovement(Entity entity) {
		if (entity == null) return;

		for (ru.framework2d.physics.PhysicalInterface physical : entity.lstPhysicals) {
			if (physical instanceof PhysicalShape) {
				((PhysicalShape) physical).movement.stop();
			}
		}
	}

	private LogicalOwnership ownershipOf(Entity entity) {
		if (entity == null) return null;

		for (Component component : entity.lstComponents) {
			if (component instanceof LogicalOwnership) return (LogicalOwnership) component;
		}

		return null;
	}

	private String ownerNameOf(UnitClass unit) {
		if (unit == null) return "";

		LogicalOwnership ownership = ownershipOf(unit.entity);
		if (ownership == null) return "";
		if (ownership.owner != null) return ownership.owner.name.value;

		return ownership.ownerName.value;
	}

	private boolean belongsTo(UnitClass unit, String playerName) {
		if (playerName == null || playerName.length() == 0) return false;

		String owner = ownerNameOf(unit);
		return owner.length() > 0 && owner.contentEquals(playerName);
	}

	private boolean isControlled(UnitClass unit) {
		if (unit == null) return false;

		LogicalOwnership ownership = ownershipOf(unit.entity);
		return ownership != null && ownership.isControlled.value;
	}

	private boolean shouldControlActiveUnit(UnitClass unit) {
		if (unit == null || unit.destroyed || !unit.remainsOnBoard.value) return false;

		LogicalOwnership ownership = ownershipOf(unit.entity);
		if (ownership == null || ownership.owner == null) return false;

		return ownership.owner.isInProgress.value;
	}

	private void syncOwnershipExist(UnitClass unit, boolean exists) {
		if (unit == null) return;

		LogicalOwnership ownership = ownershipOf(unit.entity);
		if (ownership == null || ownership.isExist.value == exists) return;

		ownership.isExist.value = exists;
		if (ownership.owner == null) return;
		ownership.isExist.commit(this, ownership.entity);
	}

	private void markLogicalUnitOnBoard(UnitClass unit, boolean onBoard) {
		if (unit == null || unit.entity == null) return;

		for (ru.framework2d.logic.LogicalInterface logical : unit.entity.lstLogicals) {
			if (!(logical instanceof LogicalUnit)) continue;

			LogicalUnit logicalUnit = (LogicalUnit) logical;

			if (onBoard && !isInsideKnownFields(logicalUnit)) continue;

			if (logicalUnit.inField.value != onBoard) {
				logicalUnit.inField.value = onBoard;
			}
		}
	}

	private boolean isInsideKnownFields(LogicalUnit unit) {
		if (unit == null) return false;

		return isInsideKnownFields(unit, unit.position.x.value, unit.position.y.value);
	}

	/**
	 * True when the point lies on every field the unit is checked against, the same way
	 * {@link ru.framework2d.logic.fields.HandlerFields} reads the desk for a moving unit.
	 */
	private boolean isInsideKnownFields(LogicalUnit unit, double x, double y) {
		if (unit == null) return false;

		placeProbe.set(x, y, unit.position.z.value);

		for (LogicalField field : unit.lstFieldsToCheck) {
			if (field == null || !field.isEnabled.value) continue;

			if (field.checkEscape(placeProbe)) return false;
		}

		return true;
	}

	/** The desk logical attached to the unit, null when the entity carries none. */
	private LogicalUnit logicalUnitOf(UnitClass unit) {
		if (unit == null || unit.entity == null) return null;

		for (ru.framework2d.logic.LogicalInterface logical : unit.entity.lstLogicals) {
			if (logical instanceof LogicalUnit) return (LogicalUnit) logical;
		}

		return null;
	}

	private void setControlled(UnitClass unit, boolean controlled) {
		if (unit == null) return;

		LogicalOwnership ownership = ownershipOf(unit.entity);
		if (ownership == null) return;
		//HandlerPlayers forces the state through when it hands the turn over (see its
		//setControlled(ownership, controlled, force)), so an unchanged value here is already mirrored
		if (ownership.isControlled.value == controlled) return;

		ownership.isControlled.value = controlled;
		ownership.isControlled.commit(this, ownership.entity);
		Log.i(LOG_TAG, name + ": class control: " + unit.entity.name
				+ " controlled=" + controlled
				+ " eligible=" + unit.eligibleToAct
				+ " acted=" + unit.hasActedThisTurn
				+ " cell (" + unit.cellColumn + ", " + unit.cellRow + ");");
	}

	private void updateCurrentCell(UnitClass unit) {
		if (unit == null) return;

		CellGrid cell = nearestCell(unit.position.x.value, unit.position.y.value);
		if (cell == null) {
			Log.w(LOG_TAG, name + ": no grid cell found for " + unit.entity.name
					+ " at pos=(" + unit.position.x.value + ", " + unit.position.y.value + ");");
			return;
		}

		unit.cellColumn = cell.column;
		unit.cellRow = cell.row;
	}

	/** Desk cell nearest to the point, null when the map has no grid. */
	private CellGrid nearestCell(double x, double y) {
		EntityStorage storage = getEntityStorage();
		if (storage == null) return null;

		CellGrid bestCell = null;
		double bestDistance = Double.MAX_VALUE;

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

						double dx = cell.position.getX() - x;
						double dy = cell.position.getY() - y;
						double distance = dx * dx + dy * dy;

						if (distance < bestDistance) {
							bestDistance = distance;
							bestCell = cell;
						}
					}
				}
			}
		}

		if (bestCell == null) return null;

		return bestCell;
	}

	private boolean isWithinChebyshev(int c1, int r1, int c2, int r2, int range) {
		return chebyshevDistance(c1, r1, c2, r2) <= range;
	}

	private int chebyshevDistance(int c1, int r1, int c2, int r2) {
		return Math.max(Math.abs(c1 - c2), Math.abs(r1 - r2));
	}
}
