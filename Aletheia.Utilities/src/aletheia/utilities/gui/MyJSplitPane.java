/*******************************************************************************
 * Copyright (c) 2014, 2018 Quim Testar.
 *
 * This file is part of the Aletheia Proof Assistant.
 *
 * The Aletheia Proof Assistant is free software: you can redistribute it and/or
 * modify it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the License,
 * or (at your option) any later version.
 *
 * The Aletheia Proof Assistant is distributed in the hope that it will be
 * useful, but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero
 * General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with the Aletheia Proof Assistant. If not, see
 * <http://www.gnu.org/licenses/>.
 ******************************************************************************/
package aletheia.utilities.gui;

import java.awt.Component;
import java.awt.Graphics;

import javax.swing.JButton;
import javax.swing.JSplitPane;
import javax.swing.SwingUtilities;
import javax.swing.plaf.SplitPaneUI;
import javax.swing.plaf.basic.BasicSplitPaneDivider;
import javax.swing.plaf.basic.BasicSplitPaneUI;

/**
 * An extension of the JSplitPane with the capability of setting de divider
 * position even if the container is not valid. The desired position is saved to
 * use once we get painted.
 *
 * @see #setDividerLocationOrCollapseWhenValid(double)
 *
 * @author Quim Testar
 */
public class MyJSplitPane extends JSplitPane
{
	private static final long serialVersionUID = -5114895971103984430L;

	public MyJSplitPane()
	{
	}

	public MyJSplitPane(int newOrientation)
	{
		super(newOrientation);
	}

	public MyJSplitPane(int newOrientation, boolean newContinuousLayout)
	{
		super(newOrientation, newContinuousLayout);
	}

	public MyJSplitPane(int newOrientation, Component newLeftComponent, Component newRightComponent)
	{
		super(newOrientation, newLeftComponent, newRightComponent);
	}

	public MyJSplitPane(int newOrientation, boolean newContinuousLayout, Component newLeftComponent, Component newRightComponent)
	{
		super(newOrientation, newContinuousLayout, newLeftComponent, newRightComponent);
	}

	private boolean setProportionalLocationWhenPainted = false;
	private double proportionalLocationWhenPainted;

	private void locateDivider()
	{
		synchronized (getTreeLock())
		{
			if (!setProportionalLocationWhenPainted)
				return;
			setProportionalLocationWhenPainted = false;
			// The layout must be up to date before and after moving the divider;
			// if not, a simultaneous resizing would open the collapsed side.
			validate();
			setDividerLocationOrCollapse(proportionalLocationWhenPainted);
			setLastDividerLocation(getDividerLocation());
			validate();
		}
	}

	private BasicSplitPaneDivider getBasicSplitPaneDivider()
	{
		SplitPaneUI ui = getUI();
		if (ui instanceof BasicSplitPaneUI)
			return ((BasicSplitPaneUI) ui).getDivider();
		else
			return null;

	}

	private JButton getButton(int nComp)
	{
		BasicSplitPaneDivider divider = getBasicSplitPaneDivider();
		if (divider != null && (nComp < divider.getComponentCount()))
		{
			Component c = divider.getComponent(nComp);
			if (c instanceof JButton)
				return (JButton) c;
		}
		return null;
	}

	private JButton getButtonLeft()
	{
		return getButton(0);
	}

	private JButton getButtonRight()
	{
		return getButton(1);
	}

	private void collapse(JButton b)
	{
		if (b != null)
			b.doClick(0);
	}

	private void collapseLeft()
	{
		collapse(getButtonLeft());
	}

	private void collapseRight()
	{
		collapse(getButtonRight());
	}

	/**
	 * If proportionalLocation is in the open interval (0,1),
	 * {@link #setDividerLocation(double)}, if not {@link #collapseLeft()} or
	 * {@link #collapseRight()}.
	 */
	public void setDividerLocationOrCollapse(double proportionalLocation)
	{
		if (proportionalLocation <= 0)
			collapseLeft();
		else if (proportionalLocation >= 1)
			collapseRight();
		else
			setDividerLocation(proportionalLocation);
	}

	public double getProportionalDividerLocation()
	{
		if (getOrientation() == VERTICAL_SPLIT)
			return ((double) getDividerLocation()) / (getHeight() - getDividerSize());
		else
			return ((double) getDividerLocation()) / (getWidth() - getDividerSize());
	}

	public boolean isCollapsedLeft()
	{
		return getDividerLocation() <= 5;
	}

	public boolean isCollapsedRight()
	{
		if (getOrientation() == VERTICAL_SPLIT)
			return getDividerLocation() >= getHeight() - getDividerSize() - 5;
		else
			return getDividerLocation() >= getWidth() - getDividerSize() - 5;
	}

	@Override
	public void paint(Graphics g)
	{
		super.paint(g);
		if (setProportionalLocationWhenPainted)
			SwingUtilities.invokeLater(this::locateDivider);
	}

	/**
	 * If this component and its parent container are valid we call to the
	 * {@link #setDividerLocationOrCollapse(double)} inmediately. If not, we
	 * save the value and the divider will be located just after the first
	 * {@link #paint(Graphics)}. Before being painted, a change of the size would
	 * open the collapsed side again.
	 */
	public void setDividerLocationOrCollapseWhenValid(double proportionalLocation)
	{
		if (isValid() && getParent() != null && getParent().isValid())
			setDividerLocationOrCollapse(proportionalLocation);
		else
			synchronized (getTreeLock())
			{
				setProportionalLocationWhenPainted = true;
				proportionalLocationWhenPainted = proportionalLocation;
			}
	}

}
