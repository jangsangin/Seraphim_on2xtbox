package com.mi.onextbox.lsp.controlcentre;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class TileLayout {
    static final int COLUMNS = 4;
    static final int ROWS_PER_PAGE = 8;
    /** Landscape grid: eight tiles across, four rows per page. */
    static final int LANDSCAPE_COLUMNS = 8;
    static final int LANDSCAPE_ROWS_PER_PAGE = 4;

    /** Rows per page at the stock tile size: a row with tile names is taller, so one row fewer fits. */
    static final int STOCK_SIZE_ROWS_PER_PAGE = 7;

    /** Portrait grid; {@code stockSize} gives tiles and spacing the stock control centre's sizes. */
    static TileLayout portrait(boolean stockSize) {
        return new TileLayout(COLUMNS, stockSize ? STOCK_SIZE_ROWS_PER_PAGE : ROWS_PER_PAGE, stockSize);
    }

    static TileLayout landscape() { return new TileLayout(LANDSCAPE_COLUMNS, LANDSCAPE_ROWS_PER_PAGE); }
    final int columns;
    final int rowsPerPage;
    /** Tiles keep the stock size and rows with names are spaced wider, instead of shrinking tiles for the name. */
    final boolean stockSize;

    TileLayout(int columns, int rowsPerPage) { this(columns, rowsPerPage, false); }

    private TileLayout(int columns, int rowsPerPage, boolean stockSize) {
        this.columns = columns;
        this.rowsPerPage = rowsPerPage;
        this.stockSize = stockSize;
    }

    int page(Cell cell) { return cell.row() / rowsPerPage; }
    int pageRow(Cell cell) { return cell.row() % rowsPerPage; }

    static final int MAX_SAVED_ROWS = 512;
    static final List<Span> SIZES = List.of(Span.SMALL, Span.WIDE, Span.TALL, Span.LARGE,
            Span.FULL_WIDE, Span.FULL_LARGE);

    record Span(int columns, int rows) {
        static final Span SMALL = new Span(1, 1);
        static final Span WIDE = new Span(2, 1);
        static final Span TALL = new Span(1, 2);
        static final Span LARGE = new Span(2, 2);
        static final Span FULL_WIDE = new Span(4, 1);
        static final Span FULL_LARGE = new Span(4, 2);

        Span {
            if ((columns != 1 && columns != 2 && columns != COLUMNS) || rows < 1 || rows > 2) {
                throw new IllegalArgumentException("Invalid tile size");
            }
        }
    }

    /** Sizes a tile can have inside an open folder. */
    static final List<Span> FOLDER_SIZES = List.of(Span.SMALL, Span.WIDE, Span.LARGE, Span.FULL_WIDE);

    record Position(int column, int row) {}

    record Cell(Position position, Span span) {
        int column() { return position.column(); }
        int row() { return position.row(); }
        Cell resize(Span size) { return new Cell(position, size); }
    }

    List<Cell> restore(List<Span> spans, List<Position> saved) {
        List<Cell> placements = new ArrayList<>(spans.size());
        for (int i = 0; i < spans.size(); i++) {
            Position position = saved.get(i);
            Cell cell = position == null ? null : new Cell(position, spans.get(i));
            placements.add(cell != null && isFree(cell, placements, null) ? cell : null);
        }
        // Reserve saved positions first so a newly added tile cannot displace them.
        for (int i = 0; i < spans.size(); i++) {
            if (placements.get(i) == null) {
                Cell next = firstFree(spans.get(i), placements, 0, MAX_SAVED_ROWS);
                if (next == null) throw new IllegalStateException("Quick settings grid is full");
                placements.set(i, next);
            }
        }
        return placements;
    }

    List<Cell> reflowFromPortrait(List<Span> spans, List<Position> portraitPositions, Set<Integer> controls) {
        List<Integer> order = new ArrayList<>(spans.size());
        for (int i = 0; i < spans.size(); i++) order.add(i);
        order.sort(Comparator.<Integer>comparingInt(i -> controls.contains(i) ? 0 : 1)
                .thenComparingInt(i -> portraitRank(portraitPositions.get(i))));
        List<Cell> placements = new ArrayList<>(Collections.nCopies(spans.size(), null));
        // A smaller tile may fill a gap left by an earlier tile spanning several cells.
        for (int index : order) {
            Cell cell = firstFree(spans.get(index), placements, 0, MAX_SAVED_ROWS);
            if (cell == null) throw new IllegalStateException("Quick settings grid is full");
            placements.set(index, cell);
        }
        return placements;
    }

    private static int portraitRank(Position position) {
        if (position == null || position.row() < 0 || position.row() >= MAX_SAVED_ROWS
                || position.column() < 0 || position.column() >= COLUMNS) return Integer.MAX_VALUE;
        return position.row() * COLUMNS + position.column();
    }

    private Cell firstFree(Span span, List<Cell> occupied, int start, int rowLimit) {
        for (int row = start / columns; row <= rowLimit - span.rows(); row++) {
            for (int column = row == start / columns ? start % columns : 0;
                 column <= columns - span.columns(); column++) {
                Cell cell = new Cell(new Position(column, row), span);
                if (isFree(cell, occupied, null)) return cell;
            }
        }
        return null;
    }

    boolean isFree(Cell cell, List<Cell> occupied, Cell except) {
        if (!isWithinGrid(cell)) return false;
        for (Cell other : occupied) {
            if (other != null && other != except && overlaps(cell, other)) return false;
        }
        return true;
    }

    boolean isWithinGrid(Cell cell) {
        return cell.column() >= 0 && cell.row() >= 0
                && cell.column() <= columns - cell.span().columns()
                && pageRow(cell) + cell.span().rows() <= rowsPerPage
                && cell.row() <= MAX_SAVED_ROWS - cell.span().rows();
    }

    static int bottomRow(List<Cell> cells) {
        int bottom = 0;
        for (Cell cell : cells) bottom = Math.max(bottom, cell.row() + cell.span().rows());
        return bottom;
    }

    private static boolean overlaps(Cell a, Cell b) {
        return a.column() < b.column() + b.span().columns()
                && b.column() < a.column() + a.span().columns()
                && a.row() < b.row() + b.span().rows()
                && b.row() < a.row() + a.span().rows();
    }

    List<Cell> createFolder(List<Cell> occupied, Cell target, Cell dragged) {
        int targetIndex = occupied.indexOf(target);
        if (targetIndex < 0) return null;
        int firstRow = page(target) * rowsPerPage;
        int endRow = firstRow + rowsPerPage;
        List<Cell> nearby = new ArrayList<>();
        List<Cell> elsewhere = new ArrayList<>();
        for (int row = firstRow; row < endRow - 1; row++) {
            for (int column = 0; column < columns - 1; column++) {
                Cell candidate = new Cell(new Position(column, row), Span.LARGE);
                if (!isWithinGrid(candidate)) continue;
                (overlaps(candidate, target) ? nearby : elsewhere).add(candidate);
            }
        }
        Comparator<Cell> preference = Comparator
                .comparingInt((Cell candidate) -> folderConflicts(occupied, target, candidate))
                .thenComparingInt(candidate -> overlaps(candidate, dragged) ? 0 : 1)
                .thenComparingInt(candidate -> Math.abs(candidate.row() - target.row())
                        + Math.abs(candidate.column() - target.column()));
        nearby.sort(preference);
        elsewhere.sort(preference);

        List<Cell> positions = placeFolderOnPage(occupied, targetIndex, nearby, false);
        if (positions != null) return positions;
        positions = placeFolderOnPage(occupied, targetIndex, nearby, true);
        if (positions != null) return positions;
        positions = placeFolderOnPage(occupied, targetIndex, elsewhere, false);
        if (positions != null) return positions;
        positions = placeFolderOnPage(occupied, targetIndex, elsewhere, true);
        if (positions != null) return positions;
        return nearby.isEmpty() ? null : afterMove(occupied, target, nearby.get(0));
    }

    private int folderConflicts(List<Cell> occupied, Cell target, Cell folder) {
        int conflicts = 0;
        for (Cell cell : occupied) {
            if (!cell.equals(target) && overlaps(cell, folder)) conflicts++;
        }
        return conflicts;
    }

    private List<Cell> placeFolderOnPage(List<Cell> occupied, int targetIndex, List<Cell> candidates,
                                         boolean repack) {
        for (Cell folder : candidates) {
            List<Cell> positions = new ArrayList<>(occupied);
            positions.set(targetIndex, folder);
            List<Integer> movable = new ArrayList<>();
            int used = area(folder);
            for (int i = 0; i < occupied.size(); i++) {
                if (i == targetIndex) continue;
                Cell cell = occupied.get(i);
                if (page(cell) != page(folder)) continue;
                used += area(cell);
                if (repack || overlaps(cell, folder)) {
                    positions.set(i, null);
                    movable.add(i);
                }
            }
            if (used > columns * rowsPerPage) return null;
            movable.sort(Comparator.comparingInt((Integer i) -> -area(occupied.get(i))));
            if (placeFolderNeighbors(occupied, positions, movable, 0, page(folder), new HashSet<>())) {
                return positions;
            }
        }
        return null;
    }

    private static int area(Cell cell) { return cell.span().columns() * cell.span().rows(); }

    private boolean placeFolderNeighbors(List<Cell> occupied, List<Cell> positions, List<Integer> movable,
                                         int next, int page, Set<Long> tried) {
        if (next == movable.size()) return true;
        if (!tried.add(folderPageMask(positions, page))) return false;
        int index = movable.get(next);
        Cell original = occupied.get(index);
        int firstRow = page * rowsPerPage;
        List<Cell> options = new ArrayList<>();
        for (int row = firstRow; row <= firstRow + rowsPerPage - original.span().rows(); row++) {
            for (int column = 0; column <= columns - original.span().columns(); column++) {
                Cell candidate = new Cell(new Position(column, row), original.span());
                if (isFree(candidate, positions, null)) options.add(candidate);
            }
        }
        options.sort(Comparator.comparingInt(cell -> Math.abs(cell.row() - original.row())
                + Math.abs(cell.column() - original.column())));
        for (Cell option : options) {
            positions.set(index, option);
            if (placeFolderNeighbors(occupied, positions, movable, next + 1, page, tried)) return true;
            // Once only the 1×1 tiles remain, every free cell is interchangeable for fit.
            if (area(original) == 1) break;
        }
        positions.set(index, null);
        return false;
    }

    private long folderPageMask(List<Cell> positions, int page) {
        long mask = 0;
        for (Cell cell : positions) {
            if (cell == null || page(cell) != page) continue;
            for (int row = pageRow(cell); row < pageRow(cell) + cell.span().rows(); row++) {
                for (int col = cell.column(); col < cell.column() + cell.span().columns(); col++) {
                    mask |= 1L << (row * columns + col);
                }
            }
        }
        return mask;
    }

    static Span resizeDetent(Span current, Set<Span> sizes, float columns, float rows) {
        Span closest = current;
        float score = Float.POSITIVE_INFINITY;
        for (Span size : sizes) {
            float dx = columns - size.columns(), dy = rows - size.rows();
            int change = Math.abs(size.columns() - current.columns())
                    + Math.abs(size.rows() - current.rows());
            // Hold the current size across a small band on either side of the midpoint.
            float distance = dx * dx + dy * dy + .18f * change;
            if (distance < score || (distance == score && size.equals(current))) {
                closest = size;
                score = distance;
            }
        }
        return closest;
    }

    List<Cell> afterResize(List<Cell> occupied, Cell original, Span size,
                                  Set<Cell> manuallyPlaced) {
        Cell resized = original.resize(size);
        if (size.columns() == columns && original.span().columns() == columns
                && size.rows() != original.span().rows()) {
            return resizeFullWidth(occupied, original, resized);
        }
        int right = size.columns() > original.span().columns() ? 1 : 0;
        int down = size.rows() > original.span().rows() ? 1 : 0;
        List<Cell> placements = displace(occupied, original, resized, right, down);
        if (placements == null) return null;
        Comparator<Integer> visualOrder = Comparator.comparingInt(i -> rank(occupied.get(i)));
        if (size.columns() < original.span().columns() || size.rows() < original.span().rows()) {
            List<Cell> compacted = new ArrayList<>(placements);
            List<Integer> automatic = new ArrayList<>();
            for (int i = 0; i < occupied.size(); i++) {
                Cell old = occupied.get(i);
                if (rank(old) > rank(original) && !manuallyPlaced.contains(old)) {
                    automatic.add(i);
                    compacted.set(i, null);
                }
            }
            automatic.sort(visualOrder);
            int start = rank(resized) + 1;
            for (int index : automatic) {
                Cell destination = firstFree(occupied.get(index).span(), compacted, start,
                        bottomRow(occupied));
                if (destination == null) return placements;
                compacted.set(index, destination);
                start = rank(destination) + 1;
            }
            return compacted;
        }
        return placements;
    }

    private List<Cell> resizeFullWidth(List<Cell> occupied, Cell original, Cell resized) {
        int oldBottom = original.row() + original.span().rows();
        int offset = resized.span().rows() - original.span().rows();
        int pageEnd = (page(original) + 1) * rowsPerPage;
        int rowLimit = Math.min(pageEnd, bottomRow(occupied));
        if (!isWithinGrid(resized)) return null;
        int stopRow = rowLimit;
        if (offset > 0) {
            boolean[] usedRows = new boolean[rowLimit];
            for (Cell cell : occupied) {
                if (page(cell) != page(original)) continue;
                for (int row = cell.row(); row < cell.row() + cell.span().rows(); row++) usedRows[row] = true;
            }
            stopRow = oldBottom;
            while (stopRow < rowLimit && usedRows[stopRow]) stopRow++;
            if (stopRow == pageEnd) return displace(occupied, original, resized, 0, 1);
        }
        List<Cell> placements = new ArrayList<>(occupied.size());
        for (Cell cell : occupied) {
            if (cell.equals(original)) {
                placements.add(resized);
            } else if (cell.row() >= oldBottom && cell.row() < stopRow) {
                placements.add(new Cell(new Position(cell.column(), cell.row() + offset), cell.span()));
            } else {
                placements.add(cell);
            }
        }
        return placements;
    }

    List<Cell> afterMove(List<Cell> occupied, Cell original, Cell target) {
        int towardOriginX = Integer.signum(original.column() - target.column());
        int towardOriginY = Integer.signum(original.row() - target.row());
        return displace(occupied, original, target, towardOriginX, towardOriginY);
    }

    private List<Cell> displace(List<Cell> occupied, Cell original, Cell target,
                                       int preferX, int preferY) {
        if (!isWithinGrid(target) || !occupied.contains(original)) return null;
        int rowLimit = Math.max(bottomRow(occupied), target.row() + target.span().rows());
        List<Cell> placements = new ArrayList<>(occupied);
        List<Integer> displaced = new ArrayList<>();
        for (int i = 0; i < placements.size(); i++) {
            Cell cell = placements.get(i);
            if (cell.equals(original)) {
                placements.set(i, target);
            } else if (overlaps(target, cell)) {
                displaced.add(i);
                placements.set(i, null);
            }
        }
        displaced.sort(Comparator.comparingInt(i -> rank(occupied.get(i))));
        for (int index : displaced) {
            Cell destination = nearestFree(occupied.get(index), placements, preferX, preferY, rowLimit);
            if (destination == null) {
                destination = firstFree(occupied.get(index).span(), placements, rowLimit * columns, MAX_SAVED_ROWS);
                if (destination != null) rowLimit = destination.row() + destination.span().rows();
            }
            if (destination == null) return null;
            placements.set(index, destination);
        }
        return placements;
    }

    private int rank(Cell cell) { return cell.row() * columns + cell.column(); }

    private Cell nearestFree(Cell start, List<Cell> occupied, int preferX, int preferY, int rowLimit) {
        for (int distance = 1; distance < rowLimit + columns; distance++) {
            Cell best = null;
            int bestScore = Integer.MIN_VALUE;
            int firstRow = Math.max(0, start.row() - distance);
            int lastRow = Math.min(rowLimit - start.span().rows(), start.row() + distance);
            for (int row = firstRow; row <= lastRow; row++) {
                int dy = row - start.row();
                for (int col = 0; col <= columns - start.span().columns(); col++) {
                    int dx = col - start.column();
                    if (Math.abs(dx) + Math.abs(dy) != distance) continue;
                    int score = preferX * dx + preferY * dy;
                    Cell candidate = new Cell(new Position(col, row), start.span());
                    if (score > bestScore && isFree(candidate, occupied, null)) {
                        best = candidate;
                        bestScore = score;
                    }
                }
            }
            if (best != null) return best;
        }
        return null;
    }
}
